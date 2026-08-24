CREATE TABLE ticket_types (
 id UUID PRIMARY KEY, event_id UUID NOT NULL, name VARCHAR(200) NOT NULL, description TEXT,
 price NUMERIC(19,2) NOT NULL DEFAULT 0, total_quantity INTEGER NOT NULL,
 sold_quantity INTEGER NOT NULL DEFAULT 0, max_per_order INTEGER NOT NULL DEFAULT 10,
 sale_start_date TIMESTAMPTZ, sale_end_date TIMESTAMPTZ, is_active BOOLEAN NOT NULL DEFAULT TRUE,
 created_at TIMESTAMPTZ NOT NULL DEFAULT now(), updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
 CONSTRAINT chk_ticket_type_quantity CHECK (total_quantity >= 0 AND sold_quantity >= 0 AND sold_quantity <= total_quantity),
 CONSTRAINT chk_ticket_type_price CHECK (price >= 0)
);
CREATE INDEX idx_ticket_types_event ON ticket_types(event_id);
CREATE TABLE tickets (
 id UUID PRIMARY KEY, registration_id UUID NOT NULL, event_id UUID NOT NULL, ticket_type_id UUID NOT NULL,
 ticket_code VARCHAR(50) NOT NULL UNIQUE, status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
 holder_name VARCHAR(200), holder_email VARCHAR(255), holder_phone VARCHAR(30),
 checked_in_at TIMESTAMPTZ, checked_in_by UUID, created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
 CONSTRAINT chk_ticket_status CHECK (status IN ('ACTIVE','USED','CANCELLED','REFUNDED'))
);
CREATE INDEX idx_tickets_registration ON tickets(registration_id);
CREATE INDEX idx_tickets_event_status ON tickets(event_id,status);
CREATE TABLE qr_codes (
 id UUID PRIMARY KEY, ticket_id UUID NOT NULL UNIQUE REFERENCES tickets(id) ON DELETE CASCADE,
 token VARCHAR(500) NOT NULL UNIQUE, image_url TEXT, expires_at TIMESTAMPTZ,
 created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE migration_checkpoint (
 checkpoint_key VARCHAR(150) PRIMARY KEY, source_count BIGINT NOT NULL DEFAULT 0, destination_count BIGINT NOT NULL DEFAULT 0,
 source_checksum VARCHAR(128), destination_checksum VARCHAR(128), status VARCHAR(20) NOT NULL, captured_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
