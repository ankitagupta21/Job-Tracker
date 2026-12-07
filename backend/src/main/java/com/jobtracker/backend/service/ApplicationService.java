package com.jobtracker.backend.service;

import com.jobtracker.backend.entity.JobApplication;
import com.jobtracker.backend.entity.StatusHistory;
import com.jobtracker.backend.enums.ApplicationSource;
import com.jobtracker.backend.enums.ApplicationStatus;
import com.jobtracker.backend.model.CreateApplicationRequest;
import com.jobtracker.backend.model.UpdateApplicationRequest;
import com.jobtracker.backend.repository.ApplicationRepository;
import com.jobtracker.backend.repository.StatusHistoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ApplicationService {

    private final ApplicationRepository applicationRepository;
    private final StatusHistoryRepository statusHistoryRepository;

    // ── Create ──────────────────────────────────────────────────────────────

    @Transactional
    public JobApplication create(CreateApplicationRequest request) {
        // Duplicate check
        LocalDate appliedDate = request.getAppliedDate() != null
                ? request.getAppliedDate()
                : LocalDate.now();

        boolean duplicate = applicationRepository
                .existsByCompanyNameIgnoreCaseAndRoleIgnoreCaseAndAppliedDate(
                        request.getCompanyName(), request.getRole(), appliedDate);

        if (duplicate) {
            throw new IllegalArgumentException(
                    "Application for " + request.getCompanyName() +
                            " - " + request.getRole() + " already exists.");
        }

        JobApplication app = new JobApplication();
        app.setCompanyName(request.getCompanyName());
        app.setRole(request.getRole());
        app.setJobUrl(request.getJobUrl());
        app.setNotes(request.getNotes());
        app.setAppliedDate(appliedDate);
        app.setSource(ApplicationSource.MANUAL);
        app.setStatus(ApplicationStatus.APPLIED);

        return applicationRepository.save(app);
    }

    // ── Read ────────────────────────────────────────────────────────────────

    public List<JobApplication> getAll() {
        return applicationRepository.findByDeletedFalse();
    }

    public List<JobApplication> getByStatus(ApplicationStatus status) {
        return applicationRepository.findByStatusAndDeletedFalse(status);
    }

    public List<JobApplication> searchByCompany(String companyName) {
        return applicationRepository.findByCompanyNameContainingIgnoreCaseAndDeletedFalse(companyName);
    }

    public List<JobApplication> getDeleted() {
        return applicationRepository.findByDeletedTrue();
    }

    public JobApplication getById(UUID id) {
        return applicationRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Application not found: " + id));
    }

    public List<StatusHistory> getHistory(UUID applicationId) {
        getById(applicationId); // validates existence
        return statusHistoryRepository.findByApplicationIdOrderByChangedAtAsc(applicationId);
    }

    // ── Update ──────────────────────────────────────────────────────────────

    @Transactional
    public JobApplication update(UUID id, UpdateApplicationRequest request) {
        JobApplication app = getById(id);

        if (request.getCompanyName() != null)
            app.setCompanyName(request.getCompanyName());
        if (request.getRole() != null)
            app.setRole(request.getRole());
        if (request.getJobUrl() != null)
            app.setJobUrl(request.getJobUrl());
        if (request.getNotes() != null)
            app.setNotes(request.getNotes());

        if (request.getStatus() != null) {
            changeStatus(app, request.getStatus(), StatusHistory.ChangeSource.MANUAL);
        }

        app.setLastUpdated(LocalDateTime.now());
        return applicationRepository.save(app);
    }

    // ── Delete ──────────────────────────────────────────────────────────────

    @Transactional
    public void delete(UUID id) {
        JobApplication app = getById(id);
        app.setDeleted(true);
        app.setLastUpdated(LocalDateTime.now());
        applicationRepository.save(app);
    }

    @Transactional
    public JobApplication restore(UUID id) {
        JobApplication app = getById(id);
        app.setDeleted(false);
        app.setLastUpdated(LocalDateTime.now());
        return applicationRepository.save(app);
    }

    // ── Status changes ──────────────────────────────────────────────────────

    /**
     * The one place an application's status changes, for both manual edits and the Gmail
     * scanner. The new status and its history row are saved together, inside the caller's
     * transaction (or a new one), so they succeed or fail as one.
     *
     * @return false if the application already had that status (nothing is written).
     */
    @Transactional
    public boolean changeStatus(JobApplication app, ApplicationStatus newStatus,
                                StatusHistory.ChangeSource source) {
        ApplicationStatus oldStatus = app.getStatus();
        if (newStatus.equals(oldStatus)) {
            return false;
        }

        StatusHistory history = new StatusHistory();
        history.setApplication(app);
        history.setOldStatus(oldStatus);
        history.setNewStatus(newStatus);
        history.setChangedBy(source);
        history.setChangedAt(LocalDateTime.now());
        statusHistoryRepository.save(history);

        app.setStatus(newStatus);
        app.setLastUpdated(LocalDateTime.now());
        applicationRepository.save(app);
        return true;
    }
}
