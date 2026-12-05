package com.jobtracker.backend;

import com.jobtracker.backend.ai.OllamaService;
import com.jobtracker.backend.gmail.GmailService;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Base class for integration tests: the whole app runs against a real Postgres 15 in Docker.
 *
 * <ul>
 *   <li>Postgres is real, and Flyway builds its schema from db/migration exactly as on a
 *       user's machine.</li>
 *   <li>Gmail, Ollama and Kafka are replaced with Mockito fakes: tests must not depend on a
 *       real inbox, a slow and non-deterministic LLM, or a message broker.</li>
 *   <li>The container is started once and shared by every test class (the "singleton
 *       container" pattern). All tests also share one Spring context because they declare
 *       the same fakes here, so Spring and Postgres start only once per run.</li>
 *   <li>Every table is emptied before each test, so tests can't affect each other.</li>
 * </ul>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
public abstract class IntegrationTest {

    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15");

    static {
        // Stopped automatically when the test JVM exits.
        POSTGRES.start();
    }

    @MockitoBean
    protected KafkaTemplate<String, Object> kafkaTemplate;

    @MockitoBean
    protected GmailService gmailService;

    @MockitoBean
    protected OllamaService ollamaService;

    @Autowired
    protected JdbcTemplate jdbc;

    @BeforeEach
    void emptyAllTables() {
        jdbc.execute("TRUNCATE applications, status_history, gmail_threads, interview_prep, scan_state CASCADE");
    }
}
