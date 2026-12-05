-- V2: fix two column limits and index the foreign keys.

-- notes was varchar(255): saving longer notes failed with a server error.
ALTER TABLE applications ALTER COLUMN notes TYPE text;

-- job_url was varchar(255): job links with tracking parameters (LinkedIn,
-- Workday) are often longer. 2048 matches the longest URLs browsers handle well.
ALTER TABLE applications ALTER COLUMN job_url TYPE varchar(2048);

-- Postgres does not index foreign key columns automatically. Without these,
-- loading one application's history, or deleting an application, reads the
-- whole table. The history index also covers the ORDER BY changed_at used
-- by StatusHistoryRepository.findByApplicationIdOrderByChangedAtAsc.
CREATE INDEX IF NOT EXISTS idx_status_history_application_changed_at
    ON status_history (application_id, changed_at);
CREATE INDEX IF NOT EXISTS idx_gmail_threads_application
    ON gmail_threads (application_id);
