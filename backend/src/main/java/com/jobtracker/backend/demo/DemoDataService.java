package com.jobtracker.backend.demo;

import com.jobtracker.backend.entity.JobApplication;
import com.jobtracker.backend.entity.StatusHistory;
import com.jobtracker.backend.enums.ApplicationSource;
import com.jobtracker.backend.enums.ApplicationStatus;
import com.jobtracker.backend.repository.ApplicationRepository;
import com.jobtracker.backend.repository.StatusHistoryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

import static com.jobtracker.backend.enums.ApplicationStatus.*;

/**
 * Loads a realistic set of sample applications so the app can be explored without
 * connecting Gmail. Writes straight to the database (no Kafka events) and only runs
 * against an empty database, so it can never overwrite real data.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DemoDataService {

    private final ApplicationRepository applicationRepository;
    private final StatusHistoryRepository statusHistoryRepository;

    private record Sample(String company, String role, ApplicationSource source, int daysAgo,
                          String notes, ApplicationStatus... path) {}

    // path = every status the application moved through, in order (first one is the initial status)
    private static final List<Sample> SAMPLES = List.of(
            new Sample("Stripe", "Backend Engineer", ApplicationSource.GMAIL, 42,
                    "Referred by a former colleague. Final round was system design.",
                    APPLIED, ONLINE_TEST, INTERVIEW, OFFERED),
            new Sample("Atlassian", "Software Engineer II", ApplicationSource.GMAIL, 38,
                    "Two coding rounds + a values interview.",
                    APPLIED, ONLINE_TEST, INTERVIEW),
            new Sample("Google", "Software Engineer, Infra", ApplicationSource.MANUAL, 35,
                    "Phone screen next week. Revise graphs and DP.",
                    APPLIED, INTERVIEW),
            new Sample("Microsoft", "SDE 2", ApplicationSource.GMAIL, 33,
                    null,
                    APPLIED, ONLINE_TEST, REJECTED),
            new Sample("Razorpay", "Backend Engineer", ApplicationSource.GMAIL, 30,
                    "Take-home assignment due Friday.",
                    APPLIED, ONLINE_TEST),
            new Sample("Flipkart", "SDE 2", ApplicationSource.MANUAL, 28,
                    null,
                    APPLIED, REJECTED),
            new Sample("Uber", "Software Engineer", ApplicationSource.GMAIL, 26,
                    "Recruiter reached out on LinkedIn first.",
                    APPLIED, ONLINE_TEST, INTERVIEW),
            new Sample("Zerodha", "Full Stack Engineer", ApplicationSource.MANUAL, 24,
                    "Small team, strong engineering culture.",
                    APPLIED),
            new Sample("Swiggy", "Backend Engineer", ApplicationSource.GMAIL, 22,
                    null,
                    APPLIED, REJECTED),
            new Sample("Cred", "Software Engineer", ApplicationSource.GMAIL, 20,
                    "HackerRank link expires in 5 days.",
                    APPLIED, ONLINE_TEST),
            new Sample("Adobe", "Computer Scientist", ApplicationSource.GMAIL, 18,
                    null,
                    APPLIED),
            new Sample("Walmart Global Tech", "SDE 3", ApplicationSource.MANUAL, 16,
                    "Internal referral submitted.",
                    APPLIED, INTERVIEW),
            new Sample("PhonePe", "Backend Engineer", ApplicationSource.GMAIL, 14,
                    null,
                    APPLIED, ONLINE_TEST, INTERVIEW, REJECTED),
            new Sample("Postman", "Software Engineer", ApplicationSource.MANUAL, 12,
                    "Loved their API platform. Applied via careers page.",
                    APPLIED),
            new Sample("Oracle", "Member of Technical Staff", ApplicationSource.GMAIL, 9,
                    null,
                    APPLIED, REJECTED),
            new Sample("Goldman Sachs", "Engineering Analyst", ApplicationSource.GMAIL, 7,
                    "Coding assessment scheduled.",
                    APPLIED, ONLINE_TEST),
            new Sample("Notion", "Software Engineer, Backend", ApplicationSource.MANUAL, 4,
                    null,
                    APPLIED),
            new Sample("Databricks", "Software Engineer", ApplicationSource.GMAIL, 2,
                    null,
                    APPLIED)
    );

    /** @return number of applications created, or 0 if the database already holds data. */
    @Transactional
    public int seedIfEmpty() {
        if (applicationRepository.count() > 0) {
            log.info("Demo seed skipped, database already contains applications");
            return 0;
        }

        LocalDate today = LocalDate.now();
        for (Sample sample : SAMPLES) {
            LocalDate appliedDate = today.minusDays(sample.daysAgo());
            LocalDateTime appliedAt = appliedDate.atTime(LocalTime.of(10, 30));

            JobApplication app = new JobApplication();
            app.setCompanyName(sample.company());
            app.setRole(sample.role());
            app.setJobUrl("https://example.com/careers/" + slug(sample.company()));
            app.setSource(sample.source());
            app.setNotes(sample.notes());
            app.setAppliedDate(appliedDate);
            app.setStatus(sample.path()[sample.path().length - 1]);
            app.setCreatedAt(appliedAt);

            // Spread the status changes evenly between the applied date and a few days ago.
            List<StatusHistory> histories = new ArrayList<>();
            int steps = sample.path().length - 1;
            LocalDateTime last = appliedAt;
            for (int i = 1; i <= steps; i++) {
                long gapDays = Math.max(1, (sample.daysAgo() - 1) / (steps + 1));
                last = last.plusDays(gapDays).plusHours(i);

                StatusHistory history = new StatusHistory();
                history.setOldStatus(sample.path()[i - 1]);
                history.setNewStatus(sample.path()[i]);
                history.setChangedBy(sample.source() == ApplicationSource.GMAIL
                        ? StatusHistory.ChangeSource.AUTO
                        : StatusHistory.ChangeSource.MANUAL);
                history.setChangedAt(last);
                app.setLastUpdated(last);
                histories.add(history);
            }
            if (steps == 0) {
                app.setLastUpdated(appliedAt);
            }

            JobApplication saved = applicationRepository.save(app);
            for (StatusHistory history : histories) {
                history.setApplication(saved);
                statusHistoryRepository.save(history);
            }
        }

        log.info("Demo seed complete: {} sample applications created", SAMPLES.size());
        return SAMPLES.size();
    }

    private static String slug(String name) {
        return name.toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
    }
}
