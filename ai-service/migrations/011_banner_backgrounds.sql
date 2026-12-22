CREATE TABLE banner_backgrounds (
    id UUID PRIMARY KEY,
    requester_ref TEXT NOT NULL,
    encrypted_content BYTEA NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL DEFAULT (now() + interval '24 hours')
);
CREATE INDEX banner_backgrounds_owner_idx ON banner_backgrounds(requester_ref, expires_at);
CREATE INDEX banner_backgrounds_expiry_idx ON banner_backgrounds(expires_at);
