CREATE TABLE prompt_versions (
    id UUID PRIMARY KEY,
    name TEXT NOT NULL,
    version TEXT NOT NULL,
    checksum TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    activated_at TIMESTAMPTZ,
    UNIQUE (name, version)
);

CREATE TABLE ai_runs (
    id UUID PRIMARY KEY,
    turn_id UUID NOT NULL,
    conversation_id UUID NOT NULL,
    source_message_id UUID NOT NULL,
    source_service TEXT NOT NULL,
    operation_key TEXT NOT NULL,
    attempt INTEGER NOT NULL CHECK (attempt > 0),
    requester_ref TEXT NOT NULL,
    organization_ref TEXT,
    feature TEXT NOT NULL,
    authorization_mode TEXT NOT NULL,
    authorization_ref TEXT,
    status TEXT NOT NULL,
    execution_version BIGINT NOT NULL DEFAULT 0,
    error_code TEXT,
    retryable BOOLEAN,
    deadline_at TIMESTAMPTZ NOT NULL,
    prompt_version_id UUID REFERENCES prompt_versions(id),
    provider TEXT,
    model TEXT,
    pricing_version TEXT,
    correlation_id TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (source_service, operation_key)
);

CREATE TABLE ai_jobs (
    run_id UUID PRIMARY KEY REFERENCES ai_runs(id),
    status TEXT NOT NULL,
    lease_owner TEXT,
    lease_until TIMESTAMPTZ,
    fencing_token BIGINT NOT NULL DEFAULT 0,
    execution_attempt INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ai_jobs_runnable_idx ON ai_jobs (status, next_attempt_at);

CREATE TABLE ai_run_attempts (
    run_id UUID NOT NULL REFERENCES ai_runs(id),
    execution_attempt INTEGER NOT NULL,
    status TEXT NOT NULL,
    error_code TEXT,
    started_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at TIMESTAMPTZ,
    PRIMARY KEY (run_id, execution_attempt)
);

CREATE TABLE ai_usage_events (
    id UUID PRIMARY KEY,
    provider_request_ref TEXT NOT NULL,
    run_id UUID NOT NULL REFERENCES ai_runs(id),
    execution_attempt INTEGER NOT NULL,
    pricing_version TEXT NOT NULL,
    input_tokens BIGINT NOT NULL CHECK (input_tokens >= 0),
    output_tokens BIGINT NOT NULL CHECK (output_tokens >= 0),
    cached_input_tokens BIGINT NOT NULL DEFAULT 0 CHECK (cached_input_tokens >= 0),
    estimated_cost NUMERIC NOT NULL CHECK (estimated_cost >= 0),
    settled_cost NUMERIC CHECK (settled_cost >= 0),
    state TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (provider_request_ref, run_id, execution_attempt)
);

CREATE TABLE ai_budget_reservations (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES ai_runs(id),
    requester_ref TEXT NOT NULL,
    organization_ref TEXT,
    feature TEXT NOT NULL,
    period_start TIMESTAMPTZ NOT NULL,
    period_end TIMESTAMPTZ NOT NULL,
    amount NUMERIC NOT NULL CHECK (amount >= 0),
    state TEXT NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (period_end > period_start)
);
CREATE INDEX ai_budget_bucket_idx ON ai_budget_reservations
    (requester_ref, organization_ref, feature, period_start, period_end);

CREATE TABLE ai_feedback (
    id UUID PRIMARY KEY,
    requester_ref TEXT NOT NULL,
    run_id UUID NOT NULL REFERENCES ai_runs(id),
    rating TEXT NOT NULL,
    reason_code TEXT,
    comment_redacted TEXT,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (requester_ref, run_id)
);

CREATE TABLE ai_feedback_audit (
    id UUID PRIMARY KEY,
    feedback_id UUID NOT NULL REFERENCES ai_feedback(id),
    requester_ref TEXT NOT NULL,
    run_id UUID NOT NULL REFERENCES ai_runs(id),
    action TEXT NOT NULL,
    version BIGINT NOT NULL,
    correlation_id TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE ai_idempotency_keys (
    actor TEXT NOT NULL,
    operation TEXT NOT NULL,
    key TEXT NOT NULL CHECK (key ~ '^[A-Za-z0-9._:-]{1,64}$'),
    request_hash TEXT NOT NULL,
    response_ref TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    CHECK (expires_at >= created_at + INTERVAL '7 days'),
    UNIQUE (actor, operation, key)
);

CREATE TABLE ai_result_outbox (
    event_id UUID PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES ai_runs(id),
    encrypted_payload BYTEA NOT NULL,
    status TEXT NOT NULL,
    acked_at TIMESTAMPTZ,
    ack_ref TEXT,
    purge_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
