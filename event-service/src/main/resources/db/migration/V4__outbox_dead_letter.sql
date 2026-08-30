ALTER TABLE event_outbox ADD COLUMN dead_lettered_at TIMESTAMPTZ;
ALTER TABLE event_outbox ADD COLUMN dead_letter_reason TEXT;
