CREATE TABLE IF NOT EXISTS tickets (
    id UUID PRIMARY KEY, registration_id UUID NOT NULL, event_id UUID NOT NULL, ticket_type_id UUID NOT NULL,
    ticket_code VARCHAR(50) NOT NULL UNIQUE, status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    holder_name VARCHAR(200), holder_email VARCHAR(255), holder_phone VARCHAR(30),
    checked_in_at TIMESTAMPTZ, checked_in_by UUID, created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_ticket_status CHECK (status IN ('ACTIVE','USED','CANCELLED','REFUNDED'))
);
CREATE INDEX IF NOT EXISTS idx_tickets_registration ON tickets(registration_id);
CREATE INDEX IF NOT EXISTS idx_tickets_event_status ON tickets(event_id,status);
CREATE TABLE IF NOT EXISTS qr_codes (
    id UUID PRIMARY KEY, ticket_id UUID NOT NULL UNIQUE REFERENCES tickets(id) ON DELETE CASCADE,
    token VARCHAR(500) NOT NULL UNIQUE, image_url TEXT, expires_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS migration_checkpoint (
    checkpoint_key VARCHAR(150) PRIMARY KEY, source_count BIGINT NOT NULL DEFAULT 0,
    destination_count BIGINT NOT NULL DEFAULT 0, source_checksum VARCHAR(128),
    destination_checksum VARCHAR(128), status VARCHAR(20) NOT NULL, captured_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
