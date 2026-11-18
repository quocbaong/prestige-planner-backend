ALTER TABLE ai_result_outbox
    ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    ADD COLUMN last_error_code TEXT,
    ADD COLUMN delivery_status TEXT,
    ADD COLUMN accepted BOOLEAN,
    ADD COLUMN message_id TEXT;

CREATE TABLE ai_progress_outbox (
    event_id UUID PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES ai_runs(id),
    execution_version BIGINT NOT NULL,
    payload JSONB NOT NULL,
    status TEXT NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (run_id, execution_version)
);
CREATE INDEX ai_result_delivery_due_idx ON ai_result_outbox (next_attempt_at) WHERE status = 'PENDING';
CREATE INDEX ai_progress_delivery_due_idx ON ai_progress_outbox (next_attempt_at) WHERE status = 'PENDING';
