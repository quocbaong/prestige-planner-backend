ALTER TABLE tickets
    ADD CONSTRAINT fk_tickets_ticket_type
    FOREIGN KEY (ticket_type_id) REFERENCES ticket_types(id);

CREATE INDEX IF NOT EXISTS idx_tickets_event_ticket_code
    ON tickets(event_id, ticket_code);

CREATE TABLE IF NOT EXISTS ticket_issuance (
    registration_id UUID PRIMARY KEY,
    event_id UUID NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
