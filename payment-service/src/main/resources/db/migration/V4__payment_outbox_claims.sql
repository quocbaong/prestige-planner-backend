ALTER TABLE payment_outbox
    ADD COLUMN IF NOT EXISTS claimed_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS claimed_by VARCHAR(100),
    ADD COLUMN IF NOT EXISTS next_attempt_at TIMESTAMPTZ;

CREATE INDEX IF NOT EXISTS idx_payment_outbox_claimable
    ON payment_outbox (published_at, next_attempt_at, claimed_at, occurred_at)
    WHERE published_at IS NULL;
