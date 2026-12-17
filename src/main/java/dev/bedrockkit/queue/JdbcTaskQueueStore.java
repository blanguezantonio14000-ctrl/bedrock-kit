package dev.bedrockkit.queue;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 标准 JDBC 任务队列：只依赖 JDK（javax.sql + java.sql），无 Spring、无 MyBatis、无 JSON 库。
 *
 * <p>事务边界：每个 public 方法自己开事务，成功 commit，异常 rollback。
 * 表名在构造时校验为合法标识符后才拼入 SQL，其余值一律用 PreparedStatement 绑定。</p>
 *
 * <p>时间口径：租约与重试判定统一取数据库时钟（SELECT CURRENT_TIMESTAMP），
 * 不读取应用机器时钟，避免多实例时钟漂移导致租约误判。</p>
 */
public final class JdbcTaskQueueStore implements TaskQueueStore {

    private final DataSource dataSource;
    private final String table;
    private final int backoffCapSeconds;
    private final QueueObserver observer;

    public JdbcTaskQueueStore(DataSource dataSource) {
        this(dataSource, "task_queue", TaskQueuePolicy.DEFAULT_BACKOFF_CAP_SECONDS, QueueObserver.NOOP);
    }

    public JdbcTaskQueueStore(DataSource dataSource, String table, int backoffCapSeconds) {
        this(dataSource, table, backoffCapSeconds, QueueObserver.NOOP);
    }

    public JdbcTaskQueueStore(DataSource dataSource, String table, int backoffCapSeconds, QueueObserver observer) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        if (table == null || !table.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("table 必须是合法 SQL 标识符: " + table);
        }
        this.table = table;
        this.backoffCapSeconds = Math.max(0, backoffCapSeconds);
        this.observer = observer == null ? QueueObserver.NOOP : observer;
    }

    @Override
    public long enqueue(String bizKey, String taskType, String payload, int maxAttempt) {
        Connection c = connection();
        try {
            c.setAutoCommit(false);
            Long exist = selectIdByBizKey(c, bizKey);
            if (exist != null) {
                c.rollback();
                observer.onEnqueue(exist, taskType, false);
                return exist;
            }
            String sql = "INSERT INTO " + table
                    + " (biz_key, task_type, payload, status, attempt, max_attempt, next_retry_at, create_time, update_time)"
                    + " VALUES (?, ?, ?, ?, 0, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)";
            try (PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, bizKey);
                ps.setString(2, taskType);
                ps.setString(3, payload);
                ps.setString(4, TaskQueuePolicy.PENDING);
                ps.setInt(5, maxAttempt > 0 ? maxAttempt : TaskQueuePolicy.DEFAULT_MAX_ATTEMPT);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    if (keys.next()) {
                        long id = keys.getLong(1);
                        c.commit();
                        observer.onEnqueue(id, taskType, true);
                        return id;
                    }
                }
            } catch (SQLIntegrityConstraintViolationException dup) {
                c.rollback();
                Long raced = selectIdByBizKey(c, bizKey);
                if (raced != null) {
                    observer.onEnqueue(raced, taskType, false);
                    return raced;
                }
                throw dup;
            }
            c.rollback();
            throw new SQLException("入队后未取得自增 id");
        } catch (SQLException e) {
            rollbackQuietly(c);
            throw new IllegalStateException("入队失败", e);
        } finally {
            closeQuietly(c);
        }
    }

    @Override
    public Long claimOne(String workerId, Duration lease, int limit) {
        if (workerId == null || workerId.isBlank() || limit <= 0) {
            return null;
        }
        Connection c = connection();
        try {
            c.setAutoCommit(false);
            LocalDateTime now = dbNow(c);
            LocalDateTime leaseEnd = now.plus(lease == null ? Duration.ofSeconds(TaskQueuePolicy.DEFAULT_LEASE_SECONDS) : lease);
            String select = "SELECT id FROM " + table
                    + " WHERE status = ? AND next_retry_at <= ?"
                    + " AND (lease_until IS NULL OR lease_until <= ?)"
                    + " ORDER BY next_retry_at, id LIMIT ?";
            List<Long> candidates = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(select)) {
                ps.setString(1, TaskQueuePolicy.PENDING);
                ps.setObject(2, now);
                ps.setObject(3, now);
                ps.setInt(4, Math.min(limit, 100));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        candidates.add(rs.getLong(1));
                    }
                }
            }
            String update = "UPDATE " + table
                    + " SET status = ?, lease_owner = ?, lease_until = ?, update_time = CURRENT_TIMESTAMP"
                    + " WHERE id = ? AND status = ? AND (lease_until IS NULL OR lease_until <= ?)";
            for (long id : candidates) {
                try (PreparedStatement ps = c.prepareStatement(update)) {
                    ps.setString(1, TaskQueuePolicy.RUNNING);
                    ps.setString(2, workerId);
                    ps.setObject(3, leaseEnd);
                    ps.setLong(4, id);
                    ps.setString(5, TaskQueuePolicy.PENDING);
                    ps.setObject(6, now);
                    if (ps.executeUpdate() == 1) {
                        c.commit();
                        observer.onClaim(id, workerId, true);
                        return id;
                    }
                }
            }
            c.rollback();
            return null;
        } catch (SQLException e) {
            rollbackQuietly(c);
            throw new IllegalStateException("领取任务失败", e);
        } finally {
            closeQuietly(c);
        }
    }

    @Override
    public List<Long> claimBatch(String workerId, Duration lease, int count) {
        if (workerId == null || workerId.isBlank() || count <= 0) {
            return List.of();
        }
        Connection c = connection();
        try {
            c.setAutoCommit(false);
            LocalDateTime now = dbNow(c);
            LocalDateTime leaseEnd = now.plus(lease == null ? Duration.ofSeconds(TaskQueuePolicy.DEFAULT_LEASE_SECONDS) : lease);
            String select = "SELECT id FROM " + table
                    + " WHERE status = ? AND next_retry_at <= ?"
                    + " AND (lease_until IS NULL OR lease_until <= ?)"
                    + " ORDER BY next_retry_at, id LIMIT ?";
            List<Long> candidates = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(select)) {
                ps.setString(1, TaskQueuePolicy.PENDING);
                ps.setObject(2, now);
                ps.setObject(3, now);
                ps.setInt(4, Math.min(count, 100));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        candidates.add(rs.getLong(1));
                    }
                }
            }
            String update = "UPDATE " + table
                    + " SET status = ?, lease_owner = ?, lease_until = ?, update_time = CURRENT_TIMESTAMP"
                    + " WHERE id = ? AND status = ? AND (lease_until IS NULL OR lease_until <= ?)";
            List<Long> claimed = new ArrayList<>();
            for (long id : candidates) {
                try (PreparedStatement ps = c.prepareStatement(update)) {
                    ps.setString(1, TaskQueuePolicy.RUNNING);
                    ps.setString(2, workerId);
                    ps.setObject(3, leaseEnd);
                    ps.setLong(4, id);
                    ps.setString(5, TaskQueuePolicy.PENDING);
                    ps.setObject(6, now);
                    if (ps.executeUpdate() == 1) {
                        claimed.add(id);
                    }
                }
            }
            c.commit();
            return claimed;
        } catch (SQLException e) {
            rollbackQuietly(c);
            throw new IllegalStateException("批量领取任务失败", e);
        } finally {
            closeQuietly(c);
        }
    }

    @Override
    public boolean renewLease(long taskId, String workerId, Duration lease) {
        if (workerId == null || workerId.isBlank()) {
            return false;
        }
        Connection c = connection();
        try {
            LocalDateTime now = dbNow(c);
            LocalDateTime leaseEnd = now.plus(lease == null ? Duration.ofSeconds(TaskQueuePolicy.DEFAULT_LEASE_SECONDS) : lease);
            String sql = "UPDATE " + table
                    + " SET lease_until = ?, update_time = CURRENT_TIMESTAMP"
                    + " WHERE id = ? AND lease_owner = ? AND status = ? AND lease_until > ?";
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setObject(1, leaseEnd);
                ps.setLong(2, taskId);
                ps.setString(3, workerId);
                ps.setString(4, TaskQueuePolicy.RUNNING);
                ps.setObject(5, now);
                return ps.executeUpdate() == 1;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("续租失败", e);
        } finally {
            closeQuietly(c);
        }
    }

    @Override
    public List<Task> list(String status, String taskType, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        StringBuilder sql = new StringBuilder("SELECT ").append(columns()).append(" FROM ").append(table)
                .append(" WHERE 1 = 1");
        if (status != null && !status.isBlank()) {
            sql.append(" AND status = ?");
        }
        if (taskType != null && !taskType.isBlank()) {
            sql.append(" AND task_type = ?");
        }
        sql.append(" ORDER BY id LIMIT ?");
        Connection c = connection();
        try (PreparedStatement ps = c.prepareStatement(sql.toString())) {
            int idx = 1;
            if (status != null && !status.isBlank()) {
                ps.setString(idx++, status);
            }
            if (taskType != null && !taskType.isBlank()) {
                ps.setString(idx++, taskType);
            }
            ps.setInt(idx, Math.min(limit, 1000));
            List<Task> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(read(rs));
                }
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException("查询任务失败", e);
        } finally {
            closeQuietly(c);
        }
    }

    @Override
    public int recoverExpired(int limit) {
        if (limit <= 0) {
            return 0;
        }
        Connection c = connection();
        try {
            c.setAutoCommit(false);
            LocalDateTime now = dbNow(c);
            String select = "SELECT id, attempt, max_attempt FROM " + table
                    + " WHERE status = ? AND lease_until < ? ORDER BY lease_until, id LIMIT ?";
            List<RecoverRow> rows = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(select)) {
                ps.setString(1, TaskQueuePolicy.RUNNING);
                ps.setObject(2, now);
                ps.setInt(3, Math.min(limit, 1000));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        rows.add(new RecoverRow(rs.getLong("id"), rs.getInt("attempt"), rs.getInt("max_attempt")));
                    }
                }
            }
            int recovered = 0;
            for (RecoverRow row : rows) {
                int nextAttempt = row.attempt() + 1;
                if (TaskQueuePolicy.shouldDeadLetter(nextAttempt, row.maxAttempt())) {
                    String dead = "UPDATE " + table
                            + " SET status = ?, attempt = ?, last_error = ?, lease_owner = NULL, lease_until = NULL,"
                            + " update_time = CURRENT_TIMESTAMP"
                            + " WHERE id = ? AND status = ? AND lease_until < ?";
                    try (PreparedStatement ps = c.prepareStatement(dead)) {
                        ps.setString(1, TaskQueuePolicy.DEAD);
                        ps.setInt(2, nextAttempt);
                        ps.setString(3, TaskQueuePolicy.safeError("lease expired before completion"));
                        ps.setLong(4, row.id());
                        ps.setString(5, TaskQueuePolicy.RUNNING);
                        ps.setObject(6, now);
                        recovered += ps.executeUpdate();
                        observer.onRecover(row.id(), true);
                    }
                } else {
                    LocalDateTime retry = TaskQueuePolicy.nextRetryAt(nextAttempt, now, backoffCapSeconds);
                    String pending = "UPDATE " + table
                            + " SET status = ?, attempt = ?, next_retry_at = ?, lease_owner = NULL, lease_until = NULL,"
                            + " update_time = CURRENT_TIMESTAMP"
                            + " WHERE id = ? AND status = ? AND lease_until < ?";
                    try (PreparedStatement ps = c.prepareStatement(pending)) {
                        ps.setString(1, TaskQueuePolicy.PENDING);
                        ps.setInt(2, nextAttempt);
                        ps.setObject(3, retry);
                        ps.setLong(4, row.id());
                        ps.setString(5, TaskQueuePolicy.RUNNING);
                        ps.setObject(6, now);
                        recovered += ps.executeUpdate();
                        observer.onRecover(row.id(), false);
                    }
                }
            }
            c.commit();
            return recovered;
        } catch (SQLException e) {
            rollbackQuietly(c);
            throw new IllegalStateException("回收租约失败", e);
        } finally {
            closeQuietly(c);
        }
    }

    @Override
    public Task get(long taskId) {
        Connection c = connection();
        try (PreparedStatement ps = c.prepareStatement("SELECT " + columns() + " FROM " + table + " WHERE id = ?")) {
            ps.setLong(1, taskId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? read(rs) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("读取任务失败", e);
        } finally {
            closeQuietly(c);
        }
    }

    @Override
    public Task getForOwner(long taskId, String workerId) {
        if (workerId == null || workerId.isBlank()) {
            return null;
        }
        Connection c = connection();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + columns() + " FROM " + table
                        + " WHERE id = ? AND lease_owner = ? AND status = ?")) {
            ps.setLong(1, taskId);
            ps.setString(2, workerId);
            ps.setString(3, TaskQueuePolicy.RUNNING);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? read(rs) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("读取租约任务失败", e);
        } finally {
            closeQuietly(c);
        }
    }

    @Override
    public boolean succeed(long taskId, String workerId, String result) {
        Connection c = connection();
        try {
            c.setAutoCommit(false);
            String sql = "UPDATE " + table
                    + " SET status = ?, result = ?, lease_owner = NULL, lease_until = NULL, update_time = CURRENT_TIMESTAMP"
                    + " WHERE id = ? AND lease_owner = ? AND status = ?";
            int rows;
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, TaskQueuePolicy.SUCCEEDED);
                ps.setString(2, result);
                ps.setLong(3, taskId);
                ps.setString(4, workerId);
                ps.setString(5, TaskQueuePolicy.RUNNING);
                rows = ps.executeUpdate();
            }
            c.commit();
            boolean committed = rows == 1;
            observer.onSucceed(taskId, committed);
            return committed;
        } catch (SQLException e) {
            rollbackQuietly(c);
            throw new IllegalStateException("标记成功失败", e);
        } finally {
            closeQuietly(c);
        }
    }

    @Override
    public boolean fail(long taskId, String workerId, String error) {
        Connection c = connection();
        try {
            c.setAutoCommit(false);
            Task t = getForOwnerIn(c, taskId, workerId);
            if (t == null) {
                c.rollback();
                observer.onFail(taskId, false, error);
                return false;
            }
            int nextAttempt = t.attempt() + 1;
            String safeError = TaskQueuePolicy.safeError(error);
            int rows;
            if (TaskQueuePolicy.shouldDeadLetter(nextAttempt, t.maxAttempt())) {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE " + table
                                + " SET status = ?, attempt = ?, last_error = ?, lease_owner = NULL, lease_until = NULL, update_time = CURRENT_TIMESTAMP"
                                + " WHERE id = ?")) {
                    ps.setString(1, TaskQueuePolicy.DEAD);
                    ps.setInt(2, nextAttempt);
                    ps.setString(3, safeError);
                    ps.setLong(4, taskId);
                    rows = ps.executeUpdate();
                }
            } else {
                LocalDateTime retry = TaskQueuePolicy.nextRetryAt(nextAttempt, dbNow(c), backoffCapSeconds);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE " + table
                                + " SET status = ?, attempt = ?, last_error = ?, next_retry_at = ?, lease_owner = NULL, lease_until = NULL, update_time = CURRENT_TIMESTAMP"
                                + " WHERE id = ?")) {
                    ps.setString(1, TaskQueuePolicy.PENDING);
                    ps.setInt(2, nextAttempt);
                    ps.setString(3, safeError);
                    ps.setObject(4, retry);
                    ps.setLong(5, taskId);
                    rows = ps.executeUpdate();
                }
            }
            c.commit();
            boolean committed = rows == 1;
            observer.onFail(taskId, committed, safeError);
            return committed;
        } catch (SQLException e) {
            rollbackQuietly(c);
            throw new IllegalStateException("标记失败失败", e);
        } finally {
            closeQuietly(c);
        }
    }

    @Override
    public boolean cancel(long taskId, String reason) {
        String sql = "UPDATE " + table
                + " SET status = ?, last_error = ?, lease_owner = NULL, lease_until = NULL, update_time = CURRENT_TIMESTAMP"
                + " WHERE id = ? AND status IN (?, ?)";
        Connection c = connection();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, TaskQueuePolicy.CANCELLED);
            ps.setString(2, TaskQueuePolicy.safeError(reason == null ? "cancelled" : reason));
            ps.setLong(3, taskId);
            ps.setString(4, TaskQueuePolicy.PENDING);
            ps.setString(5, TaskQueuePolicy.RUNNING);
            boolean cancelled = ps.executeUpdate() == 1;
            observer.onCancel(taskId, cancelled);
            return cancelled;
        } catch (SQLException e) {
            throw new IllegalStateException("取消任务失败", e);
        } finally {
            closeQuietly(c);
        }
    }

    @Override
    public boolean retryDead(long taskId) {
        String sql = "UPDATE " + table
                + " SET status = ?, attempt = 0, next_retry_at = CURRENT_TIMESTAMP, last_error = NULL,"
                + " lease_owner = NULL, lease_until = NULL, update_time = CURRENT_TIMESTAMP"
                + " WHERE id = ? AND status = ?";
        Connection c = connection();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, TaskQueuePolicy.PENDING);
            ps.setLong(2, taskId);
            ps.setString(3, TaskQueuePolicy.DEAD);
            boolean retried = ps.executeUpdate() == 1;
            observer.onRetryDead(taskId, retried);
            return retried;
        } catch (SQLException e) {
            throw new IllegalStateException("死信重放失败", e);
        } finally {
            closeQuietly(c);
        }
    }

    /**
     * 唯一时间源：数据库时钟。租约与重试判定一律基于它，不读取应用机器时钟。
     * 用 LOCALTIMESTAMP 而非 CURRENT_TIMESTAMP：两者在 MySQL 均返回 DATETIME，
     * 在 PostgreSQL 前者返回无时区 timestamp、后者返回 timestamptz，LOCALTIMESTAMP 跨库口径一致。
     */
    private LocalDateTime dbNow(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT LOCALTIMESTAMP");
             ResultSet rs = ps.executeQuery()) {
            if (!rs.next()) {
                throw new SQLException("无法读取数据库时钟");
            }
            return rs.getObject(1, LocalDateTime.class);
        }
    }

    private record RecoverRow(long id, int attempt, int maxAttempt) {
    }

    private Task getForOwnerIn(Connection c, long taskId, String workerId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + columns() + " FROM " + table
                        + " WHERE id = ? AND lease_owner = ? AND status = ?")) {
            ps.setLong(1, taskId);
            ps.setString(2, workerId);
            ps.setString(3, TaskQueuePolicy.RUNNING);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? read(rs) : null;
            }
        }
    }

    private Long selectIdByBizKey(Connection c, String bizKey) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM " + table + " WHERE biz_key = ?")) {
            ps.setString(1, bizKey);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    private String columns() {
        return "id, biz_key, task_type, payload, status, attempt, max_attempt,"
                + " lease_owner, lease_until, next_retry_at, last_error, result";
    }

    private Task read(ResultSet rs) throws SQLException {
        return new Task(
                rs.getLong("id"),
                rs.getString("biz_key"),
                rs.getString("task_type"),
                rs.getString("payload"),
                rs.getString("status"),
                rs.getInt("attempt"),
                rs.getInt("max_attempt"),
                rs.getString("lease_owner"),
                rs.getObject("lease_until", LocalDateTime.class),
                rs.getObject("next_retry_at", LocalDateTime.class),
                rs.getString("last_error"),
                rs.getString("result")
        );
    }

    private Connection connection() {
        try {
            return dataSource.getConnection();
        } catch (SQLException e) {
            throw new IllegalStateException("获取数据库连接失败", e);
        }
    }

    private static void rollbackQuietly(Connection c) {
        try {
            if (c != null) {
                c.rollback();
            }
        } catch (SQLException ignored) {
            // 回滚失败不覆盖原始异常
        }
    }

    private static void closeQuietly(Connection c) {
        try {
            if (c != null) {
                c.close();
            }
        } catch (SQLException ignored) {
            // 关闭失败不覆盖业务结果
        }
    }
}
