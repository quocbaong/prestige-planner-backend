ALTER TABLE event_outbox ADD COLUMN locked_at TIMESTAMPTZ;
ALTER TABLE event_outbox ADD COLUMN locked_by VARCHAR(100);
ALTER TABLE event_outbox ADD COLUMN next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT NOW();
CREATE INDEX idx_event_outbox_delivery
    ON event_outbox(next_attempt_at, occurred_at)
    WHERE published_at IS NULL;
