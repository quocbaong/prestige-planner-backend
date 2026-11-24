CREATE TABLE IF NOT EXISTS event_online_sessions (
    id UUID PRIMARY KEY,
    event_id UUID NOT NULL REFERENCES events(id) ON DELETE CASCADE,
    user_email VARCHAR(255) NOT NULL,
    session_id VARCHAR(255) NOT NULL,
    device_info VARCHAR(512),
    ip_address VARCHAR(128),
    last_heartbeat TIMESTAMP WITH TIME ZONE NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_event_user_session UNIQUE (event_id, user_email)
);

CREATE INDEX IF NOT EXISTS idx_event_online_sessions_event_email
    ON event_online_sessions(event_id, user_email);
