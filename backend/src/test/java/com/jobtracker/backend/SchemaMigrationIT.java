package com.jobtracker.backend;

import com.jobtracker.backend.entity.GmailThread;
import com.jobtracker.backend.repository.GmailThreadRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The database schema is built only by the Flyway migrations, and Hibernate's check
 * (ddl-auto=validate) accepts it. If the app started at all, validation passed; these
 * tests check the details that validation does not.
 */
class SchemaMigrationIT extends IntegrationTest {

    @Autowired Environment environment;
    @Autowired GmailThreadRepository gmailThreadRepository;

    @Test
    void allMigrationsAppliedSuccessfully() {
        List<String> applied = jdbc.queryForList(
                "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank",
                String.class);
        assertThat(applied).containsExactly("1", "2");
    }

    @Test
    void hibernateOnlyValidatesTheSchema() {
        // Guards against someone switching back to ddl-auto=update, which lets Hibernate
        // change the database behind Flyway's back.
        assertThat(environment.getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("validate");
    }

    @Test
    void constraintsHaveReadableNames() {
        // Later migrations refer to these by name (e.g. to replace the thread_id constraint).
        List<String> names = jdbc.queryForList(
                "SELECT conname FROM pg_constraint WHERE connamespace = 'public'::regnamespace",
                String.class);
        assertThat(names).contains(
                "uk_gmail_threads_thread_id",
                "uk_interview_prep_company_role",
                "fk_gmail_threads_application",
                "fk_status_history_application");
    }

    @Test
    void foreignKeysAreIndexed() {
        List<String> indexes = jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'public'", String.class);
        assertThat(indexes).contains(
                "idx_status_history_application_changed_at",
                "idx_gmail_threads_application");
    }

    @Test
    void notesAndJobUrlAllowLongValues() {
        assertThat(columnType("notes")).isEqualTo("text");
        assertThat(columnType("job_url")).isEqualTo("character varying(2048)");
    }

    @Test
    void databaseRejectsTheSameGmailThreadTwice() {
        // The scanner relies on this to never process one email thread twice.
        gmailThreadRepository.saveAndFlush(thread("thread-1"));

        assertThatThrownBy(() -> gmailThreadRepository.saveAndFlush(thread("thread-1")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private String columnType(String column) {
        return jdbc.queryForObject("""
                SELECT format_type(atttypid, atttypmod) FROM pg_attribute
                WHERE attrelid = 'applications'::regclass AND attname = ?""",
                String.class, column);
    }

    private static GmailThread thread(String threadId) {
        GmailThread thread = new GmailThread();
        thread.setThreadId(threadId);
        thread.setSubject("subject");
        return thread;
    }
}
