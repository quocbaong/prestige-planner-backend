CREATE TABLE order_idempotency (
    attendee_id UUID NOT NULL,
    idempotency_key VARCHAR(120) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    registration_id UUID REFERENCES registrations(id) ON DELETE CASCADE,
    status VARCHAR(20) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT pk_order_idempotency PRIMARY KEY (attendee_id, idempotency_key),
    CONSTRAINT chk_order_idempotency_status CHECK (status IN ('IN_PROGRESS','COMPLETED','REQUIRES_REVIEW'))
);
