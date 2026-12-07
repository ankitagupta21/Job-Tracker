package com.jobtracker.backend;

import com.google.api.services.gmail.model.Message;
import com.jobtracker.backend.ai.OllamaUnavailableException;
import com.jobtracker.backend.gmail.GmailService.ConnectionState;
import com.jobtracker.backend.scheduler.GmailScheduler;
import com.jobtracker.backend.scheduler.GmailScheduler.ScanOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * The Gmail scan with real persistence. Only the inbox (GmailService) and the LLM
 * (OllamaService) are fake; the scanner, the email parser and the database are real.
 */
class GmailScanIT extends IntegrationTest {

    /** One email in the fake inbox. aiJson is what the fake LLM answers; null means "Ollama is down". */
    record Email(String id, String threadId, LocalDateTime receivedAt,
                 String subject, String from, String aiJson) {}

    private static final LocalDateTime NOW = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);

    @Autowired GmailScheduler scheduler;

    private final List<Email> inbox = new ArrayList<>();

    @BeforeEach
    void fakeGmailAndOllama() {
        inbox.clear();
        when(gmailService.getConnectionState()).thenReturn(ConnectionState.CONNECTED);

        // Gmail lists newest first, like the real API.
        when(gmailService.listMessageIdsSince(any(), anyInt())).thenAnswer(call -> inbox.stream()
                .sorted(Comparator.comparing(Email::receivedAt).reversed())
                .map(Email::id).toList());
        when(gmailService.getMessages(anyList())).thenAnswer(call -> {
            List<String> ids = call.getArgument(0);
            return ids.stream().map(this::email).map(GmailScanIT::toMessage).toList();
        });
        when(gmailService.getSubject(any())).thenAnswer(call -> email(call.<Message>getArgument(0).getId()).subject());
        when(gmailService.getFrom(any())).thenAnswer(call -> email(call.<Message>getArgument(0).getId()).from());
        when(gmailService.getBody(any())).thenReturn("Email body");

        when(ollamaService.isAvailable()).thenReturn(true);
        when(ollamaService.generateOrThrow(anyString())).thenAnswer(call -> {
            String prompt = call.getArgument(0);
            Email email = inbox.stream().filter(e -> prompt.contains(e.subject())).findFirst().orElseThrow();
            if (email.aiJson() == null) {
                throw new OllamaUnavailableException("Read timed out", null);
            }
            return email.aiJson();
        });
    }

    @Test
    void scanCreatesApplicationsThreadsAndSavesTheMarker() {
        inbox.add(jobEmail("m1", 3, "Your application to Acme", "Acme", "Backend Engineer", "APPLIED"));
        inbox.add(jobEmail("m2", 2, "Interview invitation from Globex", "Globex", "Data Engineer", "INTERVIEW"));

        scheduler.scanGmail();

        assertThat(statusOf("Acme")).isEqualTo("APPLIED");
        assertThat(statusOf("Globex")).isEqualTo("INTERVIEW");
        assertThat(count("SELECT count(*) FROM applications WHERE source = 'GMAIL'")).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM gmail_threads")).isEqualTo(2);
        assertThat(marker()).isEqualTo(daysAgo(2)); // the newest email handled
        assertThat(scheduler.getLastReport().outcome()).isEqualTo(ScanOutcome.SUCCESS);
        assertThat(scheduler.getLastReport().message()).isEqualTo("Checked 2 emails, 2 job updates.");
    }

    @Test
    void scanningTheSameEmailsAgainCreatesNoDuplicates() {
        inbox.add(jobEmail("m1", 3, "Your application to Acme", "Acme", "Backend Engineer", "APPLIED"));
        inbox.add(jobEmail("m2", 2, "Interview invitation from Globex", "Globex", "Data Engineer", "INTERVIEW"));

        scheduler.scanGmail();
        scheduler.scanGmail(); // the fake Gmail lists the same emails again

        assertThat(count("SELECT count(*) FROM applications")).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM gmail_threads")).isEqualTo(2);
        assertThat(scheduler.getLastReport().message()).isEqualTo("Checked 0 emails, 0 job updates.");
    }

    @Test
    void laterEmailUpdatesTheExistingApplicationAndRecordsHistory() {
        inbox.add(jobEmail("m1", 3, "Your application to Acme", "Acme", "Backend Engineer", "APPLIED"));
        scheduler.scanGmail();

        inbox.add(jobEmail("m2", 1, "An update on your Acme application", "Acme", "Backend Engineer", "REJECTED"));
        scheduler.scanGmail();

        assertThat(count("SELECT count(*) FROM applications")).isEqualTo(1);
        assertThat(statusOf("Acme")).isEqualTo("REJECTED");
        List<Map<String, Object>> history = jdbc.queryForList(
                "SELECT old_status, new_status, changed_by FROM status_history");
        assertThat(history).containsExactly(
                Map.of("old_status", "APPLIED", "new_status", "REJECTED", "changed_by", "AUTO"));
    }

    @Test
    void anEmailWithTheSameStatusAddsItsThreadButNoHistory() {
        inbox.add(jobEmail("m1", 3, "Your application to Acme", "Acme", "Backend Engineer", "APPLIED"));
        scheduler.scanGmail();

        inbox.add(jobEmail("m2", 1, "Thanks for applying to Acme", "Acme", "Backend Engineer", "APPLIED"));
        scheduler.scanGmail();

        assertThat(count("SELECT count(*) FROM applications")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM gmail_threads")).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM status_history")).isZero(); // nothing changed
    }

    @Test
    void ifSavingAnEmailFailsPartWayNothingFromThatEmailIsSaved() {
        inbox.add(jobEmail("m1", 3, "Your application to Acme", "Acme", "Backend Engineer", "APPLIED"));
        scheduler.scanGmail();

        // This email would move Acme to REJECTED, but its thread id is too long for the
        // database, so the last step (recording the thread) fails after the status change.
        inbox.add(new Email("m2", "t".repeat(300), daysAgo(1), "An update on your Acme application",
                "jobs@acme.com", aiJson("Acme", "Backend Engineer", "REJECTED", 0.95)));
        scheduler.scanGmail();

        assertThat(scheduler.getLastReport().outcome()).isEqualTo(ScanOutcome.FAILED);
        assertThat(statusOf("Acme")).isEqualTo("APPLIED");                    // status change undone
        assertThat(count("SELECT count(*) FROM status_history")).isZero();    // history undone
        assertThat(count("SELECT count(*) FROM gmail_threads")).isEqualTo(1); // only the first email
        assertThat(marker()).isEqualTo(daysAgo(3));                           // will retry this email
    }

    @Test
    void ollamaOutagePausesTheScanAndTheNextScanResumesWithoutLosingEmails() {
        inbox.add(jobEmail("m1", 3, "Your application to Acme", "Acme", "Backend Engineer", "APPLIED"));
        inbox.add(new Email("m2", "t-m2", daysAgo(2), "Interview invitation from Globex",
                "jobs@globex.com", null)); // Ollama times out on this one

        scheduler.scanGmail();

        assertThat(scheduler.getLastReport().outcome()).isEqualTo(ScanOutcome.PAUSED);
        assertThat(count("SELECT count(*) FROM applications")).isEqualTo(1);
        assertThat(marker()).isEqualTo(daysAgo(3)); // stays before the email that failed

        // Ollama is back: the paused email is picked up.
        inbox.set(1, jobEmail("m2", 2, "Interview invitation from Globex", "Globex", "Data Engineer", "INTERVIEW"));
        scheduler.scanGmail();

        assertThat(scheduler.getLastReport().outcome()).isEqualTo(ScanOutcome.SUCCESS);
        assertThat(statusOf("Globex")).isEqualTo("INTERVIEW");
        assertThat(marker()).isEqualTo(daysAgo(2));
    }

    @Test
    void nonJobAndLowConfidenceEmailsAreNotTrackedButTheScanMovesPastThem() {
        inbox.add(new Email("m1", "t-m1", daysAgo(3), "Weekly job alerts for you", "alerts@jobsite.com",
                "{\"isJobApplicationEmail\": false, \"status\": \"UNKNOWN\", \"confidence\": 0.9}"));
        inbox.add(new Email("m2", "t-m2", daysAgo(2), "Thanks for your interest", "hr@initech.com",
                aiJson("Initech", "Engineer", "REJECTED", 0.4)));

        scheduler.scanGmail();

        assertThat(count("SELECT count(*) FROM applications")).isZero();
        assertThat(count("SELECT count(*) FROM gmail_threads")).isZero();
        assertThat(marker()).isEqualTo(daysAgo(2));
        assertThat(scheduler.getLastReport().message()).isEqualTo("Checked 2 emails, 0 job updates.");
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private static Email jobEmail(String id, int daysAgo, String subject,
                                  String company, String role, String status) {
        return new Email(id, "t-" + id, daysAgo(daysAgo), subject,
                "jobs@" + company.toLowerCase() + ".com", aiJson(company, role, status, 0.95));
    }

    private static String aiJson(String company, String role, String status, double confidence) {
        return """
                {"isJobApplicationEmail": true, "company": "%s", "role": "%s",
                 "status": "%s", "confidence": %s, "summary": ""}""".formatted(company, role, status, confidence);
    }

    private static LocalDateTime daysAgo(int days) {
        return NOW.minusDays(days);
    }

    private Email email(String id) {
        return inbox.stream().filter(e -> e.id().equals(id)).findFirst().orElseThrow();
    }

    private static Message toMessage(Email email) {
        return new Message()
                .setId(email.id())
                .setThreadId(email.threadId())
                .setInternalDate(email.receivedAt().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
    }

    private String statusOf(String company) {
        return jdbc.queryForObject("SELECT status FROM applications WHERE company_name = ?", String.class, company);
    }

    private int count(String sql) {
        return jdbc.queryForObject(sql, Integer.class);
    }

    private LocalDateTime marker() {
        return jdbc.queryForObject("SELECT last_scanned_at FROM scan_state", LocalDateTime.class);
    }
}
