exports.up = pgm => {
  pgm.sql(`
    ALTER TABLE conversations ALTER COLUMN pair_key TYPE TEXT;
    CREATE TABLE message_reports (
      id UUID PRIMARY KEY, conversation_id UUID NOT NULL REFERENCES conversations(id),
      message_id UUID NOT NULL REFERENCES messages(id), reporter_id VARCHAR(64),
      source VARCHAR(32) NOT NULL, reason TEXT NOT NULL, status VARCHAR(24) NOT NULL DEFAULT 'OPEN',
      resolved_by VARCHAR(64), resolved_at TIMESTAMPTZ, created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );
    CREATE TABLE chat_audit_logs (
      id UUID PRIMARY KEY, actor_id VARCHAR(64), actor_role VARCHAR(24), action VARCHAR(64) NOT NULL,
      target_type VARCHAR(64) NOT NULL, target_id VARCHAR(128) NOT NULL, metadata JSONB,
      correlation_id VARCHAR(128), created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );
    CREATE INDEX messages_sender_moderation_created_idx ON messages (sender_id, created_at DESC)
      WHERE moderation_status = 'MASKED';
  `);
};

exports.down = pgm => {
  pgm.sql('DROP TABLE chat_audit_logs, message_reports');
};
