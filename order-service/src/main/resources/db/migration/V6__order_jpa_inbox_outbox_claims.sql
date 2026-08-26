CREATE TABLE IF NOT EXISTS inbox_event (
    event_id UUID PRIMARY KEY,
    event_type VARCHAR(200) NOT NULL,
    correlation_id VARCHAR(200) NOT NULL,
    delivery_count INTEGER NOT NULL DEFAULT 1,
    received_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS sample_order (
    id UUID PRIMARY KEY,
    description TEXT
);

CREATE TABLE IF NOT EXISTS sample_order_side_effect (
    source_event_id UUID PRIMARY KEY,
    order_id UUID NOT NULL,
    effect VARCHAR(100) NOT NULL
);

ALTER TABLE outbox_event
    ADD COLUMN IF NOT EXISTS claimed_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS claimed_by VARCHAR(100),
    ADD COLUMN IF NOT EXISTS next_attempt_at TIMESTAMPTZ;

CREATE INDEX IF NOT EXISTS idx_order_outbox_claimable
    ON outbox_event(published_at, next_attempt_at, claimed_at, occurred_at)
    WHERE published_at IS NULL;
