CREATE TABLE event_idempotency_keys (
    actor_id UUID NOT NULL,
    operation VARCHAR NOT NULL,
    idem_key VARCHAR(64) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    resource_id UUID, -- Filled by the create transaction before it commits.
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (actor_id, operation, idem_key)
);
