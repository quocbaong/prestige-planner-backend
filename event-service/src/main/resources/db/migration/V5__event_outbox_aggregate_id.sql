ALTER TABLE event_outbox ADD COLUMN aggregate_id UUID;
ALTER TABLE event_outbox ADD CONSTRAINT event_outbox_aggregate_id_required
    CHECK (aggregate_id IS NOT NULL) NOT VALID;
