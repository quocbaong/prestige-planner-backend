ALTER TABLE tickets ADD COLUMN owner_id UUID NULL, ADD COLUMN token_version INT NOT NULL DEFAULT 1, ADD COLUMN transferred_at TIMESTAMPTZ NULL;

CREATE INDEX idx_tickets_owner_id ON tickets (owner_id);
