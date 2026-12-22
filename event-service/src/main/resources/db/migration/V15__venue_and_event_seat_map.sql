ALTER TABLE venues
    ADD COLUMN IF NOT EXISTS blueprint_url TEXT,
    ADD COLUMN IF NOT EXISTS seat_map_json JSONB;

ALTER TABLE events
    ADD COLUMN IF NOT EXISTS venue_id UUID REFERENCES venues(id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS seat_map_json JSONB;

CREATE INDEX IF NOT EXISTS idx_events_venue_id ON events (venue_id);

