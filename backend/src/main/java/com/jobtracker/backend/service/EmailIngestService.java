package com.jobtracker.backend.service;

import com.jobtracker.backend.entity.GmailThread;
import com.jobtracker.backend.entity.JobApplication;
import com.jobtracker.backend.entity.StatusHistory;
import com.jobtracker.backend.enums.ApplicationSource;
import com.jobtracker.backend.enums.ApplicationStatus;
import com.jobtracker.backend.repository.ApplicationRepository;
import com.jobtracker.backend.repository.GmailThreadRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Saves what the scanner found in one email. Everything happens in a single transaction:
 * finding or creating the application, changing its status (with history), and recording
 * the email thread as handled. If any step fails, none of it is saved, so a failed scan
 * can never leave an application changed without its thread recorded.
 *
 * <p>The slow part, asking the LLM what the email means, happens before this is called,
 * so no database transaction is held open while waiting for Ollama.
 */
@Service
@RequiredArgsConstructor
public class EmailIngestService {

    private final ApplicationRepository applicationRepository;
    private final GmailThreadRepository gmailThreadRepository;
    private final ApplicationService applicationService;

    @Transactional
    public void record(String threadId, String subject, LocalDateTime receivedAt,
                       String company, String role, ApplicationStatus status) {
        JobApplication app = findOrCreateApplication(company, role, status);
        applicationService.changeStatus(app, status, StatusHistory.ChangeSource.AUTO);

        GmailThread thread = new GmailThread();
        thread.setApplication(app);
        thread.setThreadId(threadId);
        thread.setSubject(subject);
        thread.setReceivedAt(receivedAt);
        gmailThreadRepository.save(thread);
    }

    /** Matches on company only for now (see the roadmap item on multi-role matching). */
    private JobApplication findOrCreateApplication(String companyName, String role, ApplicationStatus status) {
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
}
