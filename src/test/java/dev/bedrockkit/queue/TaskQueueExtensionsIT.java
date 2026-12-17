package dev.bedrockkit.queue;

import dev.bedrockkit.SimpleDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** 队列扩展能力集成测试：批量领取、续租、查询、取消、死信重放、observer。 */
class TaskQueueExtensionsIT {

    private DataSource dataSource;
    private JdbcTaskQueueStore store;
    private AtomicInteger enqueued;
    private AtomicInteger cancelled;

    @BeforeEach
    void setUp() throws Exception {
        Properties p = new Properties();
        p.setProperty("url", "jdbc:h2:mem:bedrock-ext;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        p.setProperty("user", "sa");
        p.setProperty("driver", "org.h2.Driver");
        dataSource = new SimpleDataSource(p);
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute("DROP TABLE IF EXISTS task_queue");
            var in = getClass().getClassLoader().getResourceAsStream("db/task_queue_mysql.sql");
            assertNotNull(in);
            String ddl = new String(in.readAllBytes());
            for (String stmt : ddl.split(";")) {
                StringBuilder sql = new StringBuilder();
                for (String line : stmt.split("\\R")) {
                    if (!line.trim().startsWith("--")) sql.append(line).append('\n');
                }
                if (!sql.toString().isBlank()) s.execute(sql.toString());
            }
        }
        enqueued = new AtomicInteger();
        cancelled = new AtomicInteger();
        QueueObserver observer = new QueueObserver() {
            @Override
            public void onEnqueue(long taskId, String taskType, boolean created) {
                enqueued.incrementAndGet();
            }

            @Override
            public void onCancel(long taskId, boolean ok) {
                if (ok) cancelled.incrementAndGet();
            }
        };
        store = new JdbcTaskQueueStore(dataSource, "task_queue", 300, observer);
    }

    @AfterEach
    void tearDown() throws Exception {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute("DROP TABLE IF EXISTS task_queue");
        }
    }

    @Test
    void claimBatchAndRenewLease() {
        long a = store.enqueue("ext-1", "TYPE_A", "{}", 3);
        long b = store.enqueue("ext-2", "TYPE_A", "{}", 3);
        List<Long> claimed = store.claimBatch("worker-1", Duration.ofMinutes(2), 10);
        assertEquals(2, claimed.size());
        assertTrue(claimed.contains(a) && claimed.contains(b));

        assertTrue(store.renewLease(a, "worker-1", Duration.ofMinutes(5)));
        assertFalse(store.renewLease(a, "wrong-worker", Duration.ofMinutes(5)));
        Task t = store.get(a);
        assertNotNull(t.leaseUntil());
        assertTrue(t.leaseUntil().isAfter(java.time.LocalDateTime.now().plusMinutes(3)));
    }

    @Test
    void listFilterByStatusAndType() {
        store.enqueue("ext-3", "TYPE_A", "{}", 3);
        store.enqueue("ext-4", "TYPE_B", "{}", 3);
        assertEquals(1, store.list(TaskQueuePolicy.PENDING, "TYPE_A", 10).size());
        assertEquals(2, store.list(TaskQueuePolicy.PENDING, null, 10).size());
        assertTrue(store.list(TaskQueuePolicy.RUNNING, null, 10).isEmpty());
    }

    @Test
    void cancelAndRetryDead() {
        long id = store.enqueue("ext-5", "TYPE_A", "{}", 1);
        store.claimOne("worker-1", Duration.ofMinutes(2), 1);
        assertTrue(store.cancel(id, "user requested"));
        assertEquals(TaskQueuePolicy.CANCELLED, store.get(id).status());
        assertFalse(store.cancel(id, "again"), "CANCELLED 不可再次取消");

        long dead = store.enqueue("ext-6", "TYPE_A", "{}", 1);
        store.claimOne("worker-1", Duration.ofMinutes(2), 1);
        assertTrue(store.fail(dead, "worker-1", "boom"));
        assertEquals(TaskQueuePolicy.DEAD, store.get(dead).status());
        assertTrue(store.retryDead(dead));
        Task revived = store.get(dead);
        assertEquals(TaskQueuePolicy.PENDING, revived.status());
        assertEquals(0, revived.attempt());
        assertFalse(store.retryDead(dead), "非 DEAD 不可重放");
    }

    @Test
    void observerReceivesEvents() {
        store.enqueue("ext-7", "TYPE_A", "{}", 3);
        store.enqueue("ext-7", "TYPE_A", "{}", 3);
        assertEquals(2, enqueued.get(), "首次创建与幂等命中都应回调");
        long id = store.enqueue("ext-8", "TYPE_A", "{}", 3);
        store.claimOne("worker-1", Duration.ofMinutes(2), 1);
        store.cancel(id, "stop");
        assertEquals(1, cancelled.get());
    }
}
