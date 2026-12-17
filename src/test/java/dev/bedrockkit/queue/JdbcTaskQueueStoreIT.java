package dev.bedrockkit.queue;

import dev.bedrockkit.SimpleDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

/** 队列存储集成测试：H2 MySQL 兼容模式跑真实 SQL；设 BEDROCK_DB_* 环境变量可改跑真实 MySQL。 */
class JdbcTaskQueueStoreIT {

    private DataSource dataSource;
    private JdbcTaskQueueStore store;

    @BeforeEach
    void setUp() throws Exception {
        String envUrl = System.getenv("BEDROCK_DB_URL");
        Properties p = new Properties();
        if (envUrl != null && !envUrl.isBlank()) {
            p.setProperty("url", envUrl);
            p.setProperty("user", requireEnv("BEDROCK_DB_USER"));
            p.setProperty("password", requireEnv("BEDROCK_DB_PASSWORD"));
            p.setProperty("driver", "com.mysql.cj.jdbc.Driver");
        } else {
            p.setProperty("url", "jdbc:h2:mem:bedrock;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
            p.setProperty("user", "sa");
            p.setProperty("driver", "org.h2.Driver");
        }
        dataSource = new SimpleDataSource(p);
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute("DROP TABLE IF EXISTS task_queue");
            s.execute("DROP TABLE IF EXISTS task_dead_letter");
            String ddl = readDdl();
            for (String stmt : ddl.split(";")) {
                StringBuilder sql = new StringBuilder();
                for (String line : stmt.split("\\R")) {
                    if (!line.trim().startsWith("--")) {
                        sql.append(line).append('\n');
                    }
                }
                if (!sql.toString().isBlank()) {
                    s.execute(sql.toString());
                }
            }
        }
        store = new JdbcTaskQueueStore(dataSource);
    }

    @AfterEach
    void tearDown() throws Exception {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute("DROP TABLE IF EXISTS task_queue");
            s.execute("DROP TABLE IF EXISTS task_dead_letter");
        }
    }

    /** 幂等入队：同 bizKey 重复调用返回同一 id，表中只有一行。 */
    @Test
    void enqueueIsIdempotent() {
        long first = store.enqueue("biz-1", "TYPE", "{}", 3);
        long second = store.enqueue("biz-1", "TYPE", "{\"changed\":true}", 3);
        assertEquals(first, second);
        Task t = store.get(first);
        assertNotNull(t);
        assertEquals("{}", t.payload(), "重复入队不得覆盖原 payload");
    }

    /** 领取后只有持租约的 worker 能确认成功；租约失效后返回 false 且不改数据。 */
    @Test
    void succeedReturnsFalseWhenLeaseLost() {
        long id = store.enqueue("biz-2", "TYPE", "{}", 3);
        Long claimed = store.claimOne("worker-a", Duration.ofMinutes(2), 1);
        assertEquals(id, claimed);

        assertTrue(store.succeed(id, "worker-a", "{\"ok\":true}"));

        long id2 = store.enqueue("biz-3", "TYPE", "{}", 3);
        store.claimOne("worker-b", Duration.ofMinutes(2), 1);
        assertFalse(store.succeed(id2, "wrong-worker", "hack"), "非租约持有者不得写入成功");
        Task t = store.get(id2);
        assertEquals(TaskQueuePolicy.RUNNING, t.status());
        assertNull(t.result());
    }

    /** fail 在租约失效时返回 false，不增加 attempt、不改状态。 */
    @Test
    void failReturnsFalseWhenLeaseLost() {
        long id = store.enqueue("biz-4", "TYPE", "{}", 3);
        store.claimOne("worker-a", Duration.ofMinutes(2), 1);
        assertFalse(store.fail(id, "wrong-worker", "boom"));
        Task t = store.get(id);
        assertEquals(0, t.attempt());
        assertEquals(TaskQueuePolicy.RUNNING, t.status());
    }

    /** 失败按退避重排，attempt 递增；达到上限转 DEAD。 */
    @Test
    void failBackoffAndDeadLetter() throws Exception {
        long id = store.enqueue("biz-5", "TYPE", "{}", 2);
        store.claimOne("worker-a", Duration.ofMinutes(2), 1);
        assertTrue(store.fail(id, "worker-a", "first failure"));
        Task t = store.get(id);
        assertEquals(1, t.attempt());
        assertEquals(TaskQueuePolicy.PENDING, t.status());
        assertNotNull(t.nextRetryAt());

        // 退避 1 秒，测试中等到可领取时间，避免固定 sleep 造成不稳定
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute("UPDATE task_queue SET next_retry_at = DATEADD('SECOND', -1, CURRENT_TIMESTAMP) WHERE id = " + id);
        }
        assertEquals(id, store.claimOne("worker-a", Duration.ofMinutes(2), 1));
        assertTrue(store.fail(id, "worker-a", "second failure"));
        t = store.get(id);
        assertEquals(TaskQueuePolicy.DEAD, t.status());
        assertEquals(2, t.attempt());
    }

    /** 租约过期回收：attempt 递增；反复超时最终进 DEAD，不再无限重跑。 */
    @Test
    void recoverExpiredIncrementsAttemptAndDeadLetters() throws Exception {
        long id = store.enqueue("biz-6", "TYPE", "{}", 2);
        Long claimed = store.claimOne("worker-a", Duration.ofSeconds(1), 1);
        assertEquals(id, claimed);

        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute("UPDATE task_queue SET lease_until = DATEADD('SECOND', -10, CURRENT_TIMESTAMP) WHERE id = " + id);
        }

        assertEquals(1, store.recoverExpired(10));
        Task t = store.get(id);
        assertEquals(1, t.attempt(), "回收必须计入 attempt，否则永远不会死信");
        assertEquals(TaskQueuePolicy.PENDING, t.status());
        assertNull(t.leaseOwner());

        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute("UPDATE task_queue SET next_retry_at = DATEADD('SECOND', -1, CURRENT_TIMESTAMP) WHERE id = " + id);
        }
        assertEquals(id, store.claimOne("worker-b", Duration.ofSeconds(1), 1));
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute("UPDATE task_queue SET lease_until = DATEADD('SECOND', -10, CURRENT_TIMESTAMP) WHERE id = " + id);
        }
        store.recoverExpired(10);
        t = store.get(id);
        assertEquals(TaskQueuePolicy.DEAD, t.status(), "达到 maxAttempt 后必须进死信");
        assertEquals(2, t.attempt());
    }

    /** 时间源统一：领取与重试判定使用数据库时钟，不受应用时钟影响。 */
    @Test
    void usesDatabaseClockForLeaseAndRetry() throws Exception {
        long id = store.enqueue("biz-7", "TYPE", "{}", 3);
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute("UPDATE task_queue SET next_retry_at = DATEADD('SECOND', 60, CURRENT_TIMESTAMP) WHERE id = " + id);
        }
        assertNull(store.claimOne("worker-a", Duration.ofMinutes(2), 1), "未到重试时间不得领取");

        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute("UPDATE task_queue SET next_retry_at = DATEADD('SECOND', -60, CURRENT_TIMESTAMP) WHERE id = " + id);
        }
        assertEquals(id, store.claimOne("worker-a", Duration.ofMinutes(2), 1));
        Task t = store.get(id);
        assertNotNull(t.leaseUntil());
        assertTrue(t.leaseUntil().isAfter(LocalDateTime.now().minusMinutes(1)), "租约应基于数据库时钟计算");
    }

    private static String requireEnv(String name) {
        String v = System.getenv(name);
        if (v == null || v.isBlank()) {
            throw new IllegalStateException("设置 BEDROCK_DB_URL 时也必须设置 " + name);
        }
        return v;
    }

    private static String readDdl() throws Exception {
        try (InputStream in = JdbcTaskQueueStoreIT.class.getClassLoader().getResourceAsStream("db/task_queue_mysql.sql")) {
            assertNotNull(in, "找不到建表脚本");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
