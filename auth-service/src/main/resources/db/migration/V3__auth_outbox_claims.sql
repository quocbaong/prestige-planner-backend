ALTER TABLE auth_outbox
    ADD COLUMN claimed_at TIMESTAMPTZ,
    ADD COLUMN claimed_by VARCHAR(120);

CREATE INDEX idx_auth_outbox_claimed_at
    ON auth_outbox(claimed_at)
    WHERE published_at IS NULL;
