CREATE TABLE ai_authorization_intents (
    id uuid PRIMARY KEY,
    user_id uuid NOT NULL,
    run_id varchar(64) NOT NULL UNIQUE,
    feature varchar(64) NOT NULL,
    allowed_scopes text[] NOT NULL,
    resource_constraints jsonb NOT NULL,
    created_by_client varchar(100) NOT NULL,
    request_hash varchar(64) NOT NULL,
    expires_at timestamptz NOT NULL,
    revoked_at timestamptz,
    revoke_reason text,
    access_version integer NOT NULL DEFAULT 1,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE ai_authorization_revoke_idempotency (
    client varchar(100) NOT NULL,
    idempotency_key varchar(255) NOT NULL,
    request_hash varchar(64) NOT NULL,
    response jsonb,
    expires_at timestamptz NOT NULL,
    PRIMARY KEY (client, idempotency_key)
);
