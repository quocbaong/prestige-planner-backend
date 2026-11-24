CREATE TABLE IF NOT EXISTS event_online_configs (
    event_id UUID PRIMARY KEY REFERENCES events(id) ON DELETE CASCADE,
    platform VARCHAR(50) NOT NULL DEFAULT 'OTHER',
    meeting_url VARCHAR(1000) NOT NULL,
    meeting_id VARCHAR(200),
    passcode VARCHAR(200),
    access_instructions TEXT,
    opens_minutes_before INTEGER NOT NULL DEFAULT 30,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_event_online_configs_platform ON event_online_configs(platform);
