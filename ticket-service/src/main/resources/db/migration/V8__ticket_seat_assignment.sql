ALTER TABLE tickets
    ADD COLUMN IF NOT EXISTS seat_key VARCHAR(120),
    ADD COLUMN IF NOT EXISTS seat_label VARCHAR(200);

CREATE UNIQUE INDEX IF NOT EXISTS uq_tickets_active_seat
    ON tickets (event_id, seat_key)
    WHERE seat_key IS NOT NULL AND status IN ('PENDING', 'ACTIVE', 'USED');

CREATE INDEX IF NOT EXISTS idx_tickets_event_seat_status
    ON tickets (event_id, status)
    WHERE seat_key IS NOT NULL;

