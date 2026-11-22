CREATE TABLE user_outbox (
    event_id UUID PRIMARY KEY,
    event_type VARCHAR(80) NOT NULL,
    aggregate_id UUID NOT NULL,
    payload JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ,
    attempts INTEGER NOT NULL DEFAULT 0,
    last_error TEXT,
    claimed_by VARCHAR(120),
    claimed_at TIMESTAMPTZ
);
CREATE INDEX idx_user_outbox_pending ON user_outbox(created_at) WHERE published_at IS NULL;
CREATE INDEX idx_user_outbox_claimed_at ON user_outbox(claimed_at) WHERE published_at IS NULL;
