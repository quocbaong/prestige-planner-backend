ALTER TABLE events
    ADD COLUMN IF NOT EXISTS timezone VARCHAR(64) NOT NULL DEFAULT 'UTC';

-- Event Service owns organizer identity after Phase 5. Legacy keeps organizer_id
-- only as a scalar on the temporary Ticket compatibility projection.
ALTER TABLE events
    DROP CONSTRAINT IF EXISTS events_organizer_id_fkey;
