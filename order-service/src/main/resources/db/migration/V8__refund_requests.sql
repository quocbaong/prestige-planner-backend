CREATE TABLE refund_requests (
  id UUID PRIMARY KEY,
  registration_id UUID NOT NULL,
  amount NUMERIC(19,2) NOT NULL,
  reason VARCHAR(255) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'REQUIRED',
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  resolved_at TIMESTAMPTZ,
  CONSTRAINT uq_refund_requests_registration UNIQUE(registration_id),
  CONSTRAINT chk_refund_requests_status CHECK(status IN ('REQUIRED','RESOLVED')),
  CONSTRAINT fk_refund_requests_registration
    FOREIGN KEY (registration_id) REFERENCES registrations(id) ON DELETE CASCADE
);
CREATE INDEX idx_refund_requests_status ON refund_requests(status, created_at);
