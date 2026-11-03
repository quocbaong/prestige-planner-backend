ALTER TABLE withdrawal_proofs ADD COLUMN version INTEGER NOT NULL DEFAULT 1 CHECK (version > 0);
ALTER TABLE withdrawal_proofs ADD COLUMN reason VARCHAR(500);

CREATE TABLE withdrawal_proof_history (
    withdrawal_id UUID NOT NULL REFERENCES withdrawal_proofs(withdrawal_id),
    version INTEGER NOT NULL CHECK (version > 0),
    content_type VARCHAR(30) NOT NULL,
    content BYTEA NOT NULL CHECK (octet_length(content) BETWEEN 1 AND 5242880),
    uploaded_by UUID NOT NULL,
    uploaded_at TIMESTAMPTZ NOT NULL,
    reason VARCHAR(500),
    PRIMARY KEY (withdrawal_id, version)
);
