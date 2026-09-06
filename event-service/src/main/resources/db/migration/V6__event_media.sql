CREATE TABLE event_media (
    id UUID PRIMARY KEY,
    owner_id UUID NOT NULL,
    content_type VARCHAR(100) NOT NULL,
    data BYTEA NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_event_media_owner_id ON event_media(owner_id);
