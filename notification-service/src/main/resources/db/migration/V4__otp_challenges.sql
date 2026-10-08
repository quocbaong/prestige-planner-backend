CREATE TABLE otp_challenges (
  id UUID PRIMARY KEY,
  email VARCHAR(320) NOT NULL,
  otp_type VARCHAR(40) NOT NULL,
  otp_hash VARCHAR(100) NOT NULL,
  attempts INT NOT NULL DEFAULT 0,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  expires_at TIMESTAMPTZ NOT NULL,
  consumed_at TIMESTAMPTZ
);

CREATE INDEX idx_otp_challenges_active
  ON otp_challenges (email, otp_type, created_at DESC)
  WHERE consumed_at IS NULL;
