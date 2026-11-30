CREATE TABLE generation_artifacts (
    id UUID PRIMARY KEY,
    requester_ref TEXT NOT NULL,
    event_id UUID,
    type TEXT NOT NULL CHECK (type IN (
        'EVENT_DRAFT', 'DESCRIPTION', 'SCHEDULE', 'TIMELINE', 'CHECKLIST',
        'BANNER', 'MARKETING_EMAIL', 'MARKETING_SOCIAL', 'ANNOUNCEMENT'
    )),
    status TEXT NOT NULL DEFAULT 'QUEUED' CHECK (status IN (
        'QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'EXPIRED'
    )),
    version INTEGER NOT NULL DEFAULT 1 CHECK (version >= 1),
    encrypted_input BYTEA NOT NULL,
    encrypted_result BYTEA,
    form_revision BIGINT,
    source_revision TEXT,
    retry_of UUID REFERENCES generation_artifacts(id),
    provider TEXT,
    error_code TEXT,
    retryable BOOLEAN,
    lease_owner TEXT,
    lease_until TIMESTAMPTZ,
    fencing_token BIGINT NOT NULL DEFAULT 0,
    provider_call_started_at TIMESTAMPTZ,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    banner_quota_charged BOOLEAN NOT NULL DEFAULT FALSE,
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX generation_artifacts_runnable_idx
    ON generation_artifacts (next_attempt_at, created_at, id)
    WHERE status IN ('QUEUED', 'RUNNING');
CREATE INDEX generation_artifacts_expiry_idx
    ON generation_artifacts (expires_at, id)
    WHERE octet_length(encrypted_input) > 0 OR encrypted_result IS NOT NULL;

-- Partial indexes cannot reference other tables. The image index supports image-only
-- expiry candidates in addition to the encrypted payloads tracked above.
CREATE TABLE generation_images (
    id UUID PRIMARY KEY,
    generation_id UUID NOT NULL REFERENCES generation_artifacts(id) ON DELETE CASCADE,
    mime_type TEXT NOT NULL,
    width INTEGER NOT NULL CHECK (width > 0),
    height INTEGER NOT NULL CHECK (height > 0),
    data BYTEA NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX generation_images_generation_idx ON generation_images (generation_id);

CREATE TABLE ai_settings (
    setting_key TEXT PRIMARY KEY,
    setting_value TEXT NOT NULL,
    value_type TEXT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_by TEXT NOT NULL
);
INSERT INTO ai_settings (setting_key, setting_value, value_type, updated_by)
VALUES ('banner.dailyGenerationsPerOrganizer', '5', 'integer', 'migration');

CREATE TABLE ai_image_neuron_usage (
    day DATE PRIMARY KEY,
    used NUMERIC NOT NULL DEFAULT 0 CHECK (used >= 0),
    reserved NUMERIC NOT NULL DEFAULT 0 CHECK (reserved >= 0),
    version BIGINT NOT NULL DEFAULT 0
);

CREATE TABLE ai_banner_quota (
    generation_id UUID PRIMARY KEY REFERENCES generation_artifacts(id),
    requester_ref TEXT NOT NULL,
    day DATE NOT NULL,
    state TEXT NOT NULL CHECK (state IN ('CHARGED', 'REFUNDED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ai_banner_quota_requester_day_idx ON ai_banner_quota (requester_ref, day);

ALTER TABLE ai_budget_reservations
    ADD COLUMN generation_id UUID REFERENCES generation_artifacts(id),
    DROP CONSTRAINT ai_budget_reservations_check1,
    ADD CONSTRAINT ai_budget_reservations_one_owner_check
        CHECK (num_nonnulls(run_id, ingestion_job_id, generation_id) = 1);

ALTER TABLE ai_usage_events
    ADD COLUMN generation_id UUID REFERENCES generation_artifacts(id),
    DROP CONSTRAINT ai_usage_events_check,
    ADD CONSTRAINT ai_usage_events_one_owner_check
        CHECK (num_nonnulls(run_id, ingestion_job_id, generation_id) = 1);
