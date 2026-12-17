package dev.bedrockkit.queue;

import dev.bedrockkit.SimpleDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 真实 MySQL 8 集成测试。需要 Docker；无 Docker 时 disabledWithoutDocker 自动跳过。
 * 通过 Testcontainers 启动 MySQL，不依赖本机 MySQL 凭据，也不把任何凭据写入文件。
 */
@Testcontainers(disabledWithoutDocker = true)
class MySqlContainerIT {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("bedrock")
            .withUsername("bedrock")
            .withPassword("bedrock_test_only");

    private JdbcTaskQueueStore store;

    @BeforeEach
    void setUp() throws Exception {
        Properties p = new Properties();
        p.setProperty("url", MYSQL.getJdbcUrl());
        p.setProperty("user", MYSQL.getUsername());
        p.setProperty("password", MYSQL.getPassword());
        p.setProperty("driver", "com.mysql.cj.jdbc.Driver");
        DataSource ds = new SimpleDataSource(p);
        store = new JdbcTaskQueueStore(ds);
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute("DROP TABLE IF EXISTS task_queue");
            s.execute("DROP TABLE IF EXISTS task_dead_letter");
            try (InputStream in = getClass().getClassLoader().getResourceAsStream("db/task_queue_mysql.sql")) {
                assertNotNull(in);
                String ddl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                for (String stmt : ddl.split(";")) {
                    StringBuilder sql = new StringBuilder();
                    for (String line : stmt.split("\\R")) {
                        if (!line.trim().startsWith("--")) sql.append(line).append('\n');
                    }
                    if (!sql.toString().isBlank()) s.execute(sql.toString());
                }
            }
        }
    }

    @Test
    void fullLifecycleOnRealMySQL() {
        long id = store.enqueue("tc-1", "TYPE", "{\"v\":1}", 2);
        assertEquals(id, store.enqueue("tc-1", "TYPE", "{\"v\":2}", 2));

        assertEquals(id, store.claimOne("worker-1", Duration.ofSeconds(60), 1));
        assertNotNull(store.getForOwner(id, "worker-1"));

        assertTrue(store.renewLease(id, "worker-1", Duration.ofSeconds(120)));
        assertTrue(store.fail(id, "worker-1", "transient"));
        Task failed = store.get(id);
        assertEquals(TaskQueuePolicy.PENDING, failed.status());
        assertEquals(1, failed.attempt());

        assertTrue(store.cancel(id, "stop"));
        assertEquals(TaskQueuePolicy.CANCELLED, store.get(id).status());
    }
}
