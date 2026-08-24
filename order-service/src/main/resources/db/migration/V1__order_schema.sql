CREATE TABLE registrations (
 id UUID PRIMARY KEY, event_id UUID NOT NULL, attendee_id UUID NOT NULL,
 status VARCHAR(20) NOT NULL DEFAULT 'PENDING', total_amount NUMERIC(19,2) NOT NULL,
 discount_amount NUMERIC(19,2) NOT NULL DEFAULT 0, final_amount NUMERIC(19,2) NOT NULL,
 coupon_code VARCHAR(50), notes TEXT, created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
 updated_at TIMESTAMPTZ NOT NULL DEFAULT now(), confirmed_at TIMESTAMPTZ, cancelled_at TIMESTAMPTZ,
 CONSTRAINT uq_registration_event_attendee UNIQUE(event_id,attendee_id),
 CONSTRAINT chk_registration_status CHECK(status IN ('PENDING','CONFIRMED','CANCELLED','REFUNDED'))
);
CREATE INDEX idx_registrations_event ON registrations(event_id);
CREATE INDEX idx_registrations_attendee ON registrations(attendee_id);
CREATE INDEX idx_registrations_status ON registrations(status);
CREATE TABLE registration_items (
 id UUID PRIMARY KEY, registration_id UUID NOT NULL REFERENCES registrations(id) ON DELETE CASCADE,
 ticket_type_id UUID NOT NULL, quantity INTEGER NOT NULL, unit_price NUMERIC(19,2) NOT NULL,
 created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE migration_checkpoint (
 checkpoint_key VARCHAR(150) PRIMARY KEY, source_count BIGINT NOT NULL DEFAULT 0,
 destination_count BIGINT NOT NULL DEFAULT 0, source_checksum VARCHAR(128), destination_checksum VARCHAR(128),
 status VARCHAR(20) NOT NULL, captured_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
