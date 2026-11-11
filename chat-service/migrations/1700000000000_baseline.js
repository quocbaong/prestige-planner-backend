exports.up = pgm => {
  pgm.sql(`
    CREATE TABLE conversations (
      id UUID PRIMARY KEY, type VARCHAR(32) NOT NULL DEFAULT 'HUMAN_CHAT',
      kind VARCHAR(16) NOT NULL DEFAULT 'DIRECT', context_type VARCHAR(24) NOT NULL,
      context_id VARCHAR(64) NOT NULL, stage VARCHAR(24) NOT NULL, previous_stage VARCHAR(24),
      handling_status VARCHAR(24) NOT NULL DEFAULT 'OPEN', topic VARCHAR(32), title VARCHAR(255),
      initiator_id VARCHAR(64) NOT NULL, vendor_id VARCHAR(64), organizer_id VARCHAR(64) NOT NULL,
      event_id VARCHAR(64), pair_key VARCHAR(140) NOT NULL UNIQUE,
      last_message_seq BIGINT NOT NULL DEFAULT 0, last_message_at TIMESTAMPTZ,
      last_message_preview VARCHAR(255), closed_at TIMESTAMPTZ, archive_after_at TIMESTAMPTZ,
      archived_at TIMESTAMPTZ, is_disputed BOOLEAN NOT NULL DEFAULT FALSE,
      archive_pending_manual_review BOOLEAN NOT NULL DEFAULT FALSE,
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(), updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );
    CREATE TABLE conversation_participants (
      conversation_id UUID NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
      user_id VARCHAR(64) NOT NULL, organization_id VARCHAR(64), role VARCHAR(24) NOT NULL,
      participant_badge VARCHAR(24), display_name VARCHAR(120) NOT NULL, avatar_url TEXT,
      last_read_seq BIGINT NOT NULL DEFAULT 0, last_delivered_seq BIGINT NOT NULL DEFAULT 0,
      pinned_at TIMESTAMPTZ, muted BOOLEAN NOT NULL DEFAULT FALSE,
      joined_at TIMESTAMPTZ NOT NULL DEFAULT NOW(), left_at TIMESTAMPTZ,
      PRIMARY KEY (conversation_id, user_id)
    );
    CREATE TABLE messages (
      id UUID PRIMARY KEY, conversation_id UUID NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
      seq BIGINT NOT NULL, sender_id VARCHAR(64) NOT NULL, sender_role VARCHAR(24) NOT NULL,
      client_message_id VARCHAR(64) NOT NULL, kind VARCHAR(24) NOT NULL, body TEXT,
      original_body TEXT, payload JSONB, moderation_status VARCHAR(24) NOT NULL DEFAULT 'CLEAN',
      moderation_reason VARCHAR(120), is_flagged BOOLEAN NOT NULL DEFAULT FALSE,
      redacted_by VARCHAR(64), redacted_at TIMESTAMPTZ, created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      UNIQUE (conversation_id, seq), UNIQUE (sender_id, client_message_id)
    );
    CREATE TABLE inbox_events (id UUID PRIMARY KEY, event_id VARCHAR(128) NOT NULL UNIQUE,
      event_type VARCHAR(128) NOT NULL, processed_at TIMESTAMPTZ NOT NULL DEFAULT NOW());
    CREATE TABLE outbox_events (id UUID PRIMARY KEY, aggregate_type VARCHAR(64) NOT NULL,
      aggregate_id VARCHAR(128) NOT NULL, event_type VARCHAR(128) NOT NULL, payload JSONB NOT NULL,
      status VARCHAR(24) NOT NULL DEFAULT 'PENDING', retry_count INTEGER NOT NULL DEFAULT 0,
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW());
    CREATE INDEX messages_conversation_seq_idx ON messages (conversation_id, seq DESC);
    CREATE INDEX participants_active_user_idx ON conversation_participants (user_id) WHERE left_at IS NULL;
    CREATE INDEX conversations_last_message_idx ON conversations (last_message_at DESC);
  `);
};

exports.down = pgm => {
  pgm.sql('DROP TABLE outbox_events, inbox_events, messages, conversation_participants, conversations');
};
