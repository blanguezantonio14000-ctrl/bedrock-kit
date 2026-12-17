package dev.bedrockkit.queue.worker;

import dev.bedrockkit.SimpleDataSource;
import dev.bedrockkit.queue.JdbcTaskQueueStore;
import dev.bedrockkit.queue.Task;
import dev.bedrockkit.queue.TaskQueuePolicy;
import dev.bedrockkit.queue.TaskQueueStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** worker 运行框架测试：领取-执行-确认、失败转 PENDING、取消不再确认、死信重放。 */
class TaskWorkerTest {

    private DataSource dataSource;
    private TaskQueueStore store;

    @BeforeEach
    void setUp() throws Exception {
        Properties p = new Properties();
        p.setProperty("url", "jdbc:h2:mem:bedrock-worker;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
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
        store = new JdbcTaskQueueStore(dataSource);
    }

    @AfterEach
    void tearDown() throws Exception {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute("DROP TABLE IF EXISTS task_queue");
        }
    }

    @Test
    void runOnceClaimsExecutesAndConfirms() {
        long id = store.enqueue("w-1", "TYPE", "{}", 3);
        AtomicInteger handled = new AtomicInteger();
        try (TaskWorker worker = new TaskWorker(store, "worker-a",
                task -> {
                    handled.incrementAndGet();
                    return "{\"ok\":true}";
                }, WorkerConfig.defaults())) {
            assertEquals(1, worker.runOnce());
        }
        assertEquals(1, handled.get());
        Task t = store.get(id);
        assertEquals(TaskQueuePolicy.SUCCEEDED, t.status());
        assertEquals("{\"ok\":true}", t.result());
    }

    @Test
    void handlerFailureGoesBackToPending() {
        long id = store.enqueue("w-2", "TYPE", "{}", 3);
        try (TaskWorker worker = new TaskWorker(store, "worker-a",
                task -> { throw new IllegalStateException("boom"); }, WorkerConfig.defaults())) {
            assertEquals(0, worker.runOnce());
        }
        Task t = store.get(id);
        assertEquals(TaskQueuePolicy.PENDING, t.status());
        assertEquals(1, t.attempt());
        assertTrue(t.lastError().contains("boom"));
    }

    @Test
    void cancelledTaskIsSkipped() {
        long id = store.enqueue("w-3", "TYPE", "{}", 3);
        store.cancel(id, "stop");
        AtomicInteger handled = new AtomicInteger();
        try (TaskWorker worker = new TaskWorker(store, "worker-a",
                task -> { handled.incrementAndGet(); return "{}"; }, WorkerConfig.defaults())) {
            worker.runOnce();
        }
        assertEquals(0, handled.get());
        assertEquals(TaskQueuePolicy.CANCELLED, store.get(id).status());
    }

    @Test
    void runTaskReplaysDeadLetter() {
        long id = store.enqueue("w-4", "TYPE", "{}", 1);
        store.claimOne("worker-a", Duration.ofMinutes(2), 1);
        store.fail(id, "worker-a", "fatal");
        assertEquals(TaskQueuePolicy.DEAD, store.get(id).status());

        AtomicInteger handled = new AtomicInteger();
        try (TaskWorker worker = new TaskWorker(store, "worker-b",
                task -> { handled.incrementAndGet(); return "{\"replayed\":true}"; }, WorkerConfig.defaults())) {
            assertTrue(worker.runTask(id));
        }
        assertEquals(1, handled.get());
        assertEquals(TaskQueuePolicy.SUCCEEDED, store.get(id).status());
    }

    @Test
    void configRejectsHeartbeatAtOrAfterLease() {
        assertThrows(IllegalArgumentException.class,
                () -> new WorkerConfig(Duration.ofSeconds(30), Duration.ofSeconds(30),
                        Duration.ofMillis(100), 5, 10));
    }
}
