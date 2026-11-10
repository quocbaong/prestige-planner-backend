exports.up = pgm => {
  pgm.sql(`ALTER TABLE conversations ADD COLUMN sla_tracking_eligible BOOLEAN NOT NULL DEFAULT TRUE;
  UPDATE conversations c SET sla_tracking_eligible = FALSE
    WHERE c.context_type IN ('SERVICE','BOOKING','RFP')
      AND EXISTS (SELECT 1 FROM messages m WHERE m.conversation_id = c.id);
  CREATE TABLE vendor_sla_feature_state (
    singleton BOOLEAN PRIMARY KEY DEFAULT TRUE CHECK (singleton),
    activated_at TIMESTAMPTZ
  );
  INSERT INTO vendor_sla_feature_state (singleton) VALUES (TRUE);
  CREATE TABLE vendor_sla_trackers (
    conversation_id UUID PRIMARY KEY REFERENCES conversations(id) ON DELETE CASCADE,
    vendor_id VARCHAR(64) NOT NULL,
    organizer_id VARCHAR(64) NOT NULL,
    first_inquiry_at TIMESTAMPTZ NOT NULL,
    deadline_at TIMESTAMPTZ NOT NULL,
    first_response_at TIMESTAMPTZ,
    response_seconds INTEGER,
    status VARCHAR(24) NOT NULL DEFAULT 'PENDING'
      CHECK (status IN ('PENDING', 'WITHIN_SLA', 'RESPONDED_LATE', 'EXPIRED_UNANSWERED', 'CANCELLED_SPAM'))
  );
  CREATE INDEX vendor_sla_trackers_vendor_inquiry_idx ON vendor_sla_trackers (vendor_id, first_inquiry_at DESC);
  CREATE INDEX vendor_sla_trackers_pending_deadline_idx ON vendor_sla_trackers (deadline_at) WHERE status = 'PENDING';
  CREATE TABLE vendor_sla_metrics (
    vendor_id VARCHAR(64) PRIMARY KEY,
    version BIGINT NOT NULL DEFAULT 0,
    response_rate DOUBLE PRECISION NOT NULL DEFAULT 100,
    avg_response_minutes INTEGER,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
  );
  CREATE INDEX outbox_pending_created_idx ON outbox_events (created_at, id) WHERE status = 'PENDING';`);
};

exports.down = pgm => { pgm.sql('DROP INDEX outbox_pending_created_idx; DROP TABLE vendor_sla_metrics, vendor_sla_trackers, vendor_sla_feature_state; ALTER TABLE conversations DROP COLUMN sla_tracking_eligible'); };
