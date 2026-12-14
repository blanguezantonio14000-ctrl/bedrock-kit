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
 */
public final class JdbcTaskQueueStore implements TaskQueueStore {

    private final DataSource dataSource;
    private final String table;
    private final int backoffCapSeconds;

    public JdbcTaskQueueStore(DataSource dataSource) {
        this(dataSource, "task_queue", TaskQueuePolicy.DEFAULT_BACKOFF_CAP_SECONDS);
    }

    public JdbcTaskQueueStore(DataSource dataSource, String table, int backoffCapSeconds) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        if (table == null || !table.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("table 必须是合法 SQL 标识符: " + table);
        }
        this.table = table;
        this.backoffCapSeconds = Math.max(0, backoffCapSeconds);
    }

    @Override
    public long enqueue(String bizKey, String taskType, String payload, int maxAttempt) {
        Connection c = connection();
        try {
            c.setAutoCommit(false);
            Long exist = selectIdByBizKey(c, bizKey);
            if (exist != null) {
                c.rollback();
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
                        return id;
                    }
                }
            } catch (SQLIntegrityConstraintViolationException dup) {
                c.rollback();
                Long raced = selectIdByBizKey(c, bizKey);
                if (raced != null) {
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
            LocalDateTime now = LocalDateTime.now();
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
    public int recoverExpired(int limit) {
        if (limit <= 0) {
            return 0;
        }
        Connection c = connection();
        try {
            c.setAutoCommit(false);
            LocalDateTime now = LocalDateTime.now();
            String select = "SELECT id FROM " + table
                    + " WHERE status = ? AND lease_until < ? ORDER BY lease_until, id LIMIT ?";
            List<Long> ids = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(select)) {
                ps.setString(1, TaskQueuePolicy.RUNNING);
                ps.setObject(2, now);
                ps.setInt(3, Math.min(limit, 1000));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        ids.add(rs.getLong(1));
                    }
                }
            }
            String update = "UPDATE " + table
                    + " SET status = ?, lease_owner = NULL, lease_until = NULL, next_retry_at = ?, update_time = CURRENT_TIMESTAMP"
                    + " WHERE id = ? AND status = ? AND lease_until < ?";
            int recovered = 0;
            for (long id : ids) {
                try (PreparedStatement ps = c.prepareStatement(update)) {
                    ps.setString(1, TaskQueuePolicy.PENDING);
                    ps.setObject(2, now);
                    ps.setLong(3, id);
                    ps.setString(4, TaskQueuePolicy.RUNNING);
                    ps.setObject(5, now);
                    recovered += ps.executeUpdate();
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
    public void succeed(long taskId, String workerId, String result) {
        Connection c = connection();
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE " + table
                        + " SET status = ?, result = ?, lease_owner = NULL, lease_until = NULL, update_time = CURRENT_TIMESTAMP"
                        + " WHERE id = ? AND lease_owner = ? AND status = ?")) {
            ps.setString(1, TaskQueuePolicy.SUCCEEDED);
            ps.setString(2, result);
            ps.setLong(3, taskId);
            ps.setString(4, workerId);
            ps.setString(5, TaskQueuePolicy.RUNNING);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("标记成功失败", e);
        } finally {
            closeQuietly(c);
        }
    }

    @Override
    public void fail(long taskId, String workerId, String error) {
        Connection c = connection();
        try {
            c.setAutoCommit(false);
            Task t = getForOwnerIn(c, taskId, workerId);
            if (t == null) {
                c.rollback();
                return;
            }
            int nextAttempt = t.attempt() + 1;
            String safeError = TaskQueuePolicy.safeError(error);
            if (TaskQueuePolicy.shouldDeadLetter(nextAttempt, t.maxAttempt())) {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE " + table
                                + " SET status = ?, attempt = ?, last_error = ?, lease_owner = NULL, lease_until = NULL, update_time = CURRENT_TIMESTAMP"
                                + " WHERE id = ?")) {
                    ps.setString(1, TaskQueuePolicy.DEAD);
                    ps.setInt(2, nextAttempt);
                    ps.setString(3, safeError);
                    ps.setLong(4, taskId);
                    ps.executeUpdate();
                }
            } else {
                LocalDateTime retry = TaskQueuePolicy.nextRetryAt(nextAttempt, LocalDateTime.now(), backoffCapSeconds);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE " + table
                                + " SET status = ?, attempt = ?, last_error = ?, next_retry_at = ?, lease_owner = NULL, lease_until = NULL, update_time = CURRENT_TIMESTAMP"
                                + " WHERE id = ?")) {
                    ps.setString(1, TaskQueuePolicy.PENDING);
                    ps.setInt(2, nextAttempt);
                    ps.setString(3, safeError);
                    ps.setObject(4, retry);
                    ps.setLong(5, taskId);
                    ps.executeUpdate();
                }
            }
            c.commit();
        } catch (SQLException e) {
            rollbackQuietly(c);
            throw new IllegalStateException("标记失败失败", e);
        } finally {
            closeQuietly(c);
        }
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
