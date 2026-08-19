CREATE TABLE auth_credentials (
  user_id UUID PRIMARY KEY,
  email VARCHAR(255) NOT NULL UNIQUE,
  password_hash VARCHAR(255) NOT NULL,
  role VARCHAR(20) NOT NULL CHECK (role IN ('ADMIN','ORGANIZER','ATTENDEE')),
  is_verified BOOLEAN NOT NULL DEFAULT FALSE,
  is_active BOOLEAN NOT NULL DEFAULT TRUE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE refresh_sessions (
  id UUID PRIMARY KEY,
  user_id UUID NOT NULL,
  token_hash VARCHAR(255) NOT NULL UNIQUE,
  is_revoked BOOLEAN NOT NULL DEFAULT FALSE,
  expires_at TIMESTAMPTZ NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  revoked_at TIMESTAMPTZ
);
CREATE INDEX idx_refresh_sessions_user ON refresh_sessions(user_id);
CREATE TABLE login_audit (
  id BIGSERIAL PRIMARY KEY, user_id UUID, email VARCHAR(255) NOT NULL,
  succeeded BOOLEAN NOT NULL, occurred_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE auth_outbox (
  event_id UUID PRIMARY KEY, event_type VARCHAR(80) NOT NULL, aggregate_id UUID NOT NULL,
  payload JSONB NOT NULL, occurred_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  published_at TIMESTAMPTZ, attempts INTEGER NOT NULL DEFAULT 0, last_error TEXT
);
CREATE INDEX idx_auth_outbox_pending ON auth_outbox(occurred_at) WHERE published_at IS NULL;
CREATE TABLE auth_signing_keys (
  key_id VARCHAR(64) PRIMARY KEY, algorithm VARCHAR(16) NOT NULL,
  private_key_pkcs8 TEXT NOT NULL, public_key_x509 TEXT NOT NULL,
  active BOOLEAN NOT NULL DEFAULT TRUE, created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX one_active_auth_key ON auth_signing_keys(active) WHERE active;

