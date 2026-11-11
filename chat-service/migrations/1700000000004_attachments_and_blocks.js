exports.up = pgm => {
  pgm.sql(`
    CREATE TABLE message_attachments (
      id UUID PRIMARY KEY,
      message_id UUID REFERENCES messages(id) ON DELETE SET NULL,
      conversation_id UUID NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
      uploader_id VARCHAR(64) NOT NULL,
      object_key VARCHAR(255) NOT NULL UNIQUE,
      file_name VARCHAR(255) NOT NULL,
      mime_type VARCHAR(120) NOT NULL,
      size_bytes BIGINT NOT NULL CHECK (size_bytes > 0 AND size_bytes <= 10485760),
      status VARCHAR(24) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'ATTACHED', 'DELETED')),
      completed_at TIMESTAMPTZ,
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );
    CREATE INDEX message_attachments_conversation_idx ON message_attachments (conversation_id, created_at DESC);
    CREATE INDEX message_attachments_pending_created_idx ON message_attachments (created_at) WHERE status = 'PENDING';

    CREATE TABLE user_blocks (
      blocker_id VARCHAR(64) NOT NULL,
      blocked_id VARCHAR(64) NOT NULL,
      reason VARCHAR(500),
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      PRIMARY KEY (blocker_id, blocked_id),
      CHECK (blocker_id <> blocked_id)
    );
    CREATE INDEX user_blocks_blocked_idx ON user_blocks (blocked_id);
    CREATE INDEX message_reports_status_created_idx ON message_reports (status, created_at DESC);
  `);
};

exports.down = pgm => {
  pgm.sql(`
    DROP INDEX IF EXISTS message_reports_status_created_idx;
    DROP TABLE IF EXISTS user_blocks, message_attachments;
  `);
};

