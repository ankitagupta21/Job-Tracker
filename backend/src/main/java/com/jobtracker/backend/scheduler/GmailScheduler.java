package com.jobtracker.backend.scheduler;

import com.google.api.services.gmail.model.Message;
import com.jobtracker.backend.ai.OllamaUnavailableException;
import com.jobtracker.backend.entity.GmailThread;
import com.jobtracker.backend.entity.JobApplication;
import com.jobtracker.backend.entity.ScanState;
import com.jobtracker.backend.entity.StatusHistory;
import com.jobtracker.backend.enums.ApplicationSource;
import com.jobtracker.backend.enums.ApplicationStatus;
import com.jobtracker.backend.gmail.GmailFetchException;
import com.jobtracker.backend.gmail.GmailService;
import com.jobtracker.backend.repository.ApplicationRepository;
import com.jobtracker.backend.repository.GmailThreadRepository;
import com.jobtracker.backend.repository.ScanStateRepository;
import com.jobtracker.backend.repository.StatusHistoryRepository;
import com.jobtracker.backend.utils.EmailParser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Scans Gmail for job-application emails.
 *
 * <p>The scan marker ({@link ScanState#getLastScannedAt()}) is the received time of the last
 * email that was fully handled. Emails are processed oldest first and the marker is saved
 * after each one, so if a scan stops part-way (Ollama down, Gmail or database error) the
 * next scan resumes exactly where it stopped and no email is skipped.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class GmailScheduler {

    /** Safety cap on how many matching emails one scan will look at. */
    private static final int MAX_IDS_PER_SCAN = 2000;

    private final GmailService gmailService;
    private final EmailParser emailParser;
    private final ApplicationRepository applicationRepository;
    private final StatusHistoryRepository statusHistoryRepository;
    private final GmailThreadRepository gmailThreadRepository;
    private final ScanStateRepository scanStateRepository;

    @Value("${gmail.scan.enabled}")
    private boolean scanEnabled;

    /** How many emails are downloaded from Gmail at a time. */
    @Value("${gmail.scan.batch-size:25}")
    private int batchSize;

    /** How far back the very first scan looks. */
    @Value("${gmail.scan.initial-lookback-days:30}")
    private int initialLookbackDays;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final ExecutorService manualScanExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "gmail-manual-scan");
        thread.setDaemon(true);
        return thread;
    });
    private volatile ScanReport lastReport;

    public enum ScanOutcome { SUCCESS, SKIPPED, PAUSED, FAILED }

    /** Result of the most recent scan, shown on the Settings page. */
    public record ScanReport(LocalDateTime finishedAt, ScanOutcome outcome, String message) {}

    @Scheduled(fixedDelay = 1800000) // every 30 minutes, counted from the end of the last scan
    public void scheduledScan() {
        scanGmail();
    }

    /**
     * Starts a scan in the background so HTTP requests return immediately.
     *
     * @return false if a scan is already running.
     */
    public boolean triggerScanAsync() {
        if (running.get()) {
            return false;
        }
        manualScanExecutor.submit(this::scanGmail);
        return true;
    }

    public boolean isScanning() {
        return running.get();
    }

    public ScanReport getLastReport() {
        return lastReport;
    }

    /** Runs a scan on the calling thread. Does nothing if another scan is already running. */
    public void scanGmail() {
        if (!running.compareAndSet(false, true)) {
            log.info("Gmail scan skipped: another scan is already running");
            return;
        }
        try {
            doScan();
        } catch (Exception e) {
            // Last-resort guard so an unexpected bug never kills the scheduler thread.
            report(ScanOutcome.FAILED, "Scan failed unexpectedly: " + e.getMessage());
            log.error("Gmail scan failed unexpectedly", e);
        } finally {
            running.set(false);
        }
    }

    private void doScan() {
        if (!scanEnabled) {
            log.info("Gmail scan skipped: scanning is disabled (gmail.scan.enabled=false)");
            return;
        }
        // Only a working connection may scan.
        switch (gmailService.getConnectionState()) {
            case NOT_CONFIGURED -> {
                log.info("Gmail scan skipped: Gmail not configured (no credentials.json)");
                report(ScanOutcome.SKIPPED, "Gmail is not configured.");
                return;
            }
            case NOT_CONNECTED -> {
                log.info("Gmail scan skipped: Gmail not connected yet (connect it in Settings)");
                report(ScanOutcome.SKIPPED, "Gmail is not connected.");
                return;
            }
            case TOKEN_INVALID -> {
                log.warn("Gmail scan skipped: Gmail rejected the stored token (expired or revoked) "
                        + "or Google is unreachable. Reconnect Gmail in Settings if this persists; "
                        + "the scan marker is unchanged, so no emails are skipped");
                report(ScanOutcome.SKIPPED, "Gmail connection expired or Google is unreachable.");
                return;
            }
            case CONNECTED -> { /* proceed */ }
        }

        ScanState state = scanStateRepository.findAll().stream().findFirst().orElseGet(ScanState::new);
        LocalDateTime since = state.getLastScannedAt() != null
                ? state.getLastScannedAt()
                : LocalDateTime.now().minusDays(initialLookbackDays);
        log.info("Starting Gmail scan for emails received after {}", since);

        List<String> ids;
        try {
            ids = new ArrayList<>(gmailService.listMessageIdsSince(since, MAX_IDS_PER_SCAN));
        } catch (GmailFetchException e) {
            log.error("Gmail scan failed, will retry on next scan: {}", e.getMessage(), e);
            report(ScanOutcome.FAILED, "Couldn't read Gmail: " + e.getMessage());
            return;
        }
        Collections.reverse(ids); // Gmail lists newest first; process oldest first

        int checked = 0;
        int tracked = 0;
        for (int start = 0; start < ids.size(); start += batchSize) {
            List<Message> batch;
            try {
                batch = new ArrayList<>(gmailService.getMessages(
                        ids.subList(start, Math.min(start + batchSize, ids.size()))));
            } catch (GmailFetchException e) {
                log.error("Gmail scan stopped after {} emails, will resume on next scan: {}",
                        checked, e.getMessage(), e);
                report(ScanOutcome.FAILED, summary(checked, tracked)
                        + " Stopped: couldn't read Gmail. It will resume on the next scan.");
                return;
            }
            batch.sort(Comparator.comparing(Message::getInternalDate));

            for (Message message : batch) {
                LocalDateTime receivedAt = toLocalDateTime(message.getInternalDate());
                if (state.getLastScannedAt() != null && !receivedAt.isAfter(state.getLastScannedAt())) {
                    continue; // already handled; Gmail's after: filter is only second-precise
                }

                try {
                    if (processMessage(message, receivedAt)) {
                        tracked++;
                    }
                } catch (OllamaUnavailableException e) {
                    log.warn("Gmail scan paused after {} emails: Ollama unavailable ({}). "
                            + "It will resume from this email on the next scan.", checked, e.getMessage());
                    report(ScanOutcome.PAUSED, summary(checked, tracked)
                            + " Paused: Ollama is not responding. It will resume on the next scan.");
                    return;
                } catch (DataAccessException | TransactionException e) {
                    log.error("Gmail scan stopped after {} emails: database error, will resume on "
                            + "next scan", checked, e);
                    report(ScanOutcome.FAILED, summary(checked, tracked)
                            + " Stopped: database error. It will resume on the next scan.");
                    return;
                } catch (Exception e) {
                    // A problem with this one email (e.g. unusual formatting). Skipping it is
                    // safer than retrying forever and blocking every later email.
                    log.error("Skipping email {} that could not be processed: {}",
                            message.getId(), e.getMessage(), e);
                }

                checked++;
                state.setLastScannedAt(receivedAt);
                scanStateRepository.save(state);
            }
        }

        log.info("Gmail scan complete. Checked {} emails, {} job updates.", checked, tracked);
        report(ScanOutcome.SUCCESS, summary(checked, tracked));
    }

    /** @return true if the email updated or created a tracked application. */
    private boolean processMessage(Message message, LocalDateTime receivedAt) {
        String threadId = message.getThreadId();
        if (gmailThreadRepository.existsByThreadId(threadId)) {
            return false;
        }

        String subject = gmailService.getSubject(message);
        String from = gmailService.getFrom(message);
        String body = gmailService.getBody(message);

        EmailParser.ParsedEmail parsed = emailParser.parse(subject, from, body);
        ApplicationStatus detectedStatus = parsed.status();

        if (detectedStatus == null) {
            log.debug("Not a job application update: {}", subject);
            return false;
        }
        if (parsed.parsedByAI() && parsed.confidence() < 0.6) {
            log.warn("Low-confidence classification ({}) for '{}' from {}; not applied. "
                    + "(A review queue for these is on the roadmap.)", parsed.confidence(), subject, from);
            return false;
        }

        JobApplication app = findOrCreateApplication(parsed.company(), parsed.role(), detectedStatus);

        if (!app.getStatus().equals(detectedStatus)) {
            ApplicationStatus oldStatus = app.getStatus();
            app.setStatus(detectedStatus);
            app.setLastUpdated(LocalDateTime.now());
            applicationRepository.save(app);

            StatusHistory history = new StatusHistory();
            history.setApplication(app);
            history.setOldStatus(oldStatus);
            history.setNewStatus(detectedStatus);
            history.setChangedBy(StatusHistory.ChangeSource.AUTO);
            history.setChangedAt(LocalDateTime.now());
            statusHistoryRepository.save(history);
        }

        GmailThread thread = new GmailThread();
        thread.setApplication(app);
        thread.setThreadId(threadId);
        thread.setSubject(subject);
        thread.setReceivedAt(receivedAt);
        gmailThreadRepository.save(thread);
        return true;
    }

    private JobApplication findOrCreateApplication(String companyName,
                                                   String role,
                                                   ApplicationStatus status) {
        return applicationRepository
                .findByCompanyNameIgnoreCaseAndDeletedFalse(companyName)
                .stream().findFirst()
                .orElseGet(() -> {
                    JobApplication app = new JobApplication();
                    app.setCompanyName(companyName);
                    app.setRole(role != null ? role : "Unknown");
                    app.setSource(ApplicationSource.GMAIL);
                    app.setStatus(status);
                    app.setAppliedDate(LocalDate.now());
                    return applicationRepository.save(app);
                });
    }

    private void report(ScanOutcome outcome, String message) {
        lastReport = new ScanReport(LocalDateTime.now(), outcome, message);
    }

    private static String summary(int checked, int tracked) {
        return "Checked " + checked + (checked == 1 ? " email" : " emails") + ", "
                + tracked + (tracked == 1 ? " job update." : " job updates.");
    }

    private static LocalDateTime toLocalDateTime(Long epochMillis) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneId.systemDefault());
    }
}
