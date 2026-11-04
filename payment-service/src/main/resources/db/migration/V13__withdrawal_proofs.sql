CREATE TABLE withdrawal_proofs (
    withdrawal_id UUID PRIMARY KEY REFERENCES withdrawal_requests(id),
    content_type VARCHAR(30) NOT NULL,
    content BYTEA NOT NULL,
    uploaded_by UUID NOT NULL,
    uploaded_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (octet_length(content) BETWEEN 1 AND 5242880)
);
