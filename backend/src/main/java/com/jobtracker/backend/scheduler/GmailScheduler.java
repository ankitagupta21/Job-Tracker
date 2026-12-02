package com.jobtracker.backend.scheduler;

import com.google.api.services.gmail.model.Message;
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
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Component
@RequiredArgsConstructor
@Slf4j
public class GmailScheduler {

    private final GmailService gmailService;
    private final EmailParser emailParser;
    private final ApplicationRepository applicationRepository;
    private final StatusHistoryRepository statusHistoryRepository;
    private final GmailThreadRepository gmailThreadRepository;

    @Value("${gmail.scan.enabled}")
    private boolean scanEnabled;

    private final ScanStateRepository scanStateRepository;

    @Scheduled(fixedDelay = 1800000) // every 30 minutes
    public void scanGmail() {
        if (!scanEnabled) {
            log.info("Gmail scan skipped: scanning is disabled (gmail.scan.enabled=false)");
            return;
        }
        // Check the real connection state first. Only a working connection may scan, and
        // only a successful fetch may move the scan marker (see below).
        switch (gmailService.getConnectionState()) {
            case NOT_CONFIGURED -> {
                log.info("Gmail scan skipped: Gmail not configured (no credentials.json)");
                return;
            }
            case NOT_CONNECTED -> {
                log.info("Gmail scan skipped: Gmail not connected yet (connect it in Settings)");
                return;
            }
            case TOKEN_INVALID -> {
                log.warn("Gmail scan skipped: Gmail rejected the stored token (expired or revoked) "
                        + "or Google is unreachable. Reconnect Gmail in Settings if this persists; "
                        + "the scan marker is unchanged, so no emails are skipped");
                return;
            }
            case CONNECTED -> { /* proceed */ }
        }

        log.info("Starting Gmail scan...");
        LocalDateTime scanStartTime = LocalDateTime.now();
        ScanState state = scanStateRepository.findAll().stream().findFirst().orElse(null);
        LocalDateTime lastScannedAt = state != null ? state.getLastScannedAt() : null;

        List<Message> messages;
        try {
            messages = gmailService.fetchRecentMessages(50, lastScannedAt);
        } catch (GmailFetchException e) {
            // Leave the scan marker where it is so the next scan retries the same window.
            log.error("Gmail scan failed, will retry on next scan: {}", e.getMessage(), e);
            return;
        }

        try {
            int processed = 0;

            for (Message message : messages) {
                try {
                    String threadId = message.getThreadId();

                    if (gmailThreadRepository.existsByThreadId(threadId))
                        continue;

                    String subject = gmailService.getSubject(message);
                    String from = gmailService.getFrom(message);
                    String body = gmailService.getBody(message);

                    EmailParser.ParsedEmail parsed = emailParser.parse(subject, from, body);
                    ApplicationStatus detectedStatus = parsed.status();

                    if (detectedStatus == null) {
                        saveNeedsReview(threadId, subject, from);
                        continue;
                    }

                    if (parsed.parsedByAI() && parsed.confidence() < 0.6) {
                        saveNeedsReview(threadId, subject, from);
                        continue;
                    }

                    JobApplication app = findOrCreateApplication(
                            parsed.company(), parsed.role(), detectedStatus);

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
                    thread.setReceivedAt(LocalDateTime.now());
                    gmailThreadRepository.save(thread);

                    processed++;
                } catch (Exception e) {
                    log.error("Failed to process message {}: {}", message.getId(), e.getMessage());
                }
            }

            ScanState newState = state != null ? state : new ScanState();
            newState.setLastScannedAt(scanStartTime);
            scanStateRepository.save(newState);

            log.info("Gmail scan complete. Processed {} new emails.", processed);
        } catch (Exception e) {
            log.error("Gmail scan failed", e);
        }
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

    private void saveNeedsReview(String threadId, String subject, String from) {
        log.info("Needs review: {} from {}", subject, from);
        // Will implement needs-review queue in polish phase
    }
}