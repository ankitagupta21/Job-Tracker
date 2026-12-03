-- V1: the schema as it existed when the project moved from Hibernate's
-- ddl-auto=update to Flyway.
--
-- This file runs on two kinds of database:
--   * a new, empty database: it creates every table;
--   * a database Hibernate created earlier: the tables already exist, so the
--     CREATE TABLE statements do nothing, and the block at the end renames
--     Hibernate's generated constraint names to readable ones.
-- Either way, every database ends up with exactly the same schema.

CREATE TABLE IF NOT EXISTS applications (
    id            uuid         NOT NULL,
    company_name  varchar(255) NOT NULL,
    role          varchar(255) NOT NULL,
    job_url       varchar(255),
    status        varchar(255) NOT NULL,
    source        varchar(255) NOT NULL,
    applied_date  date,
    notes         varchar(255),
    created_at    timestamp(6) NOT NULL,
    last_updated  timestamp(6),
    deleted       boolean      NOT NULL DEFAULT false,
    CONSTRAINT applications_pkey PRIMARY KEY (id),
    CONSTRAINT applications_status_check
        CHECK (status IN ('APPLIED', 'ONLINE_TEST', 'INTERVIEW', 'OFFERED', 'REJECTED')),
    CONSTRAINT applications_source_check
        CHECK (source IN ('MANUAL', 'GMAIL'))
);

CREATE TABLE IF NOT EXISTS status_history (
    id              uuid         NOT NULL,
    application_id  uuid         NOT NULL,
    old_status      varchar(255),
    new_status      varchar(255) NOT NULL,
    changed_by      varchar(255) NOT NULL,
    changed_at      timestamp(6) NOT NULL,
    CONSTRAINT status_history_pkey PRIMARY KEY (id),
    CONSTRAINT fk_status_history_application
        FOREIGN KEY (application_id) REFERENCES applications (id),
    CONSTRAINT status_history_old_status_check
        CHECK (old_status IN ('APPLIED', 'ONLINE_TEST', 'INTERVIEW', 'OFFERED', 'REJECTED')),
    CONSTRAINT status_history_new_status_check
        CHECK (new_status IN ('APPLIED', 'ONLINE_TEST', 'INTERVIEW', 'OFFERED', 'REJECTED')),
    CONSTRAINT status_history_changed_by_check
        CHECK (changed_by IN ('MANUAL', 'AUTO'))
);

CREATE TABLE IF NOT EXISTS gmail_threads (
    id              uuid         NOT NULL,
    application_id  uuid,
    thread_id       varchar(255) NOT NULL,
    subject         varchar(255),
    received_at     timestamp(6),
    CONSTRAINT gmail_threads_pkey PRIMARY KEY (id),
    CONSTRAINT uk_gmail_threads_thread_id UNIQUE (thread_id),
    CONSTRAINT fk_gmail_threads_application
        FOREIGN KEY (application_id) REFERENCES applications (id)
);

CREATE TABLE IF NOT EXISTS interview_prep (
    id            uuid         NOT NULL,
    company       varchar(255) NOT NULL,
    role          varchar(255) NOT NULL,
    ai_response   text,
    generated_at  timestamp(6),
    CONSTRAINT interview_prep_pkey PRIMARY KEY (id),
    CONSTRAINT uk_interview_prep_company_role UNIQUE (company, role)
);

CREATE TABLE IF NOT EXISTS scan_state (
    id               uuid NOT NULL,
    last_scanned_at  timestamp(6),
    CONSTRAINT scan_state_pkey PRIMARY KEY (id)
);

-- Databases created by Hibernate: give constraints readable names, so later
-- migrations can refer to them (for example to replace the thread_id unique
-- constraint). Hibernate's names are generated deterministically, so they are
-- the same on every existing database.
ALTER TABLE applications ALTER COLUMN deleted SET DEFAULT false;

DO $$
DECLARE
    renames text[][] := ARRAY[
        ['interview_prep', 'ukgh41yug0ngw1deum5pg7jvbk6', 'uk_interview_prep_company_role'],
        ['gmail_threads',  'ukr8r05twa075ljer2l5g6ij8fi', 'uk_gmail_threads_thread_id'],
        ['gmail_threads',  'fkkyil5v4mc6d8rsiapjejl7cig', 'fk_gmail_threads_application'],
        ['status_history', 'fkmliw9631o4ol9eetr1r8l2hs2', 'fk_status_history_application']
    ];
    r text[];
BEGIN
    FOREACH r SLICE 1 IN ARRAY renames LOOP
        IF EXISTS (SELECT 1 FROM pg_constraint WHERE conname = r[2]) THEN
            EXECUTE format('ALTER TABLE %I RENAME CONSTRAINT %I TO %I', r[1], r[2], r[3]);
        END IF;
    END LOOP;
END $$;
