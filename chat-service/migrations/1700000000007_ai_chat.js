exports.up = pgm => {
  pgm.sql(`
    ALTER TABLE conversations
      ADD COLUMN ai_owner_id VARCHAR(64),
      ADD COLUMN ai_lifecycle VARCHAR(16) CHECK (ai_lifecycle IN ('OPEN', 'ARCHIVED')),
      ADD COLUMN ai_context JSONB,
      ADD COLUMN locale VARCHAR(8),
      ADD COLUMN version INTEGER NOT NULL DEFAULT 1;

    UPDATE conversations SET type = 'HUMAN_CHAT' WHERE type IS NULL;
    ALTER TABLE conversations
      ALTER COLUMN organizer_id DROP NOT NULL,
      ALTER COLUMN pair_key DROP NOT NULL,
      ADD CONSTRAINT conversations_human_identity_check CHECK
        (type <> 'HUMAN_CHAT' OR (organizer_id IS NOT NULL AND pair_key IS NOT NULL)),
      ADD CONSTRAINT conversations_ai_identity_check CHECK
        (type <> 'AI_CHAT' OR (ai_owner_id IS NOT NULL AND ai_lifecycle IS NOT NULL));

    -- AI writers use context_type='AI', stage='AI', context_id=conversation ID,
    -- and initiator_id=owner ID to satisfy the existing NOT NULL columns.
    ALTER TABLE messages
      ADD COLUMN accepted_answer_turn_id UUID UNIQUE,
      ADD COLUMN content_status VARCHAR(16),
      ADD COLUMN content_access_refs JSONB;

    CREATE TABLE ai_turns (
      id UUID PRIMARY KEY,
      conversation_id UUID NOT NULL REFERENCES conversations(id),
      source_message_id UUID NOT NULL REFERENCES messages(id),
      current_run_id UUID,
      accepted_message_id UUID REFERENCES messages(id),
      status VARCHAR(16) NOT NULL CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'EXPIRED')),
      version INTEGER NOT NULL DEFAULT 1,
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      UNIQUE (conversation_id, source_message_id)
    );
    CREATE UNIQUE INDEX ai_turns_one_active_per_conversation
      ON ai_turns (conversation_id) WHERE status IN ('QUEUED', 'RUNNING');

    CREATE TABLE ai_run_projections (
      id UUID PRIMARY KEY,
      turn_id UUID NOT NULL REFERENCES ai_turns(id),
      attempt INTEGER NOT NULL,
      retry_of_run_id UUID REFERENCES ai_run_projections(id),
      execution_status VARCHAR(16) NOT NULL CHECK (execution_status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'EXPIRED')),
      delivery_status VARCHAR(16) NOT NULL CHECK (delivery_status IN ('PENDING', 'COMMITTED', 'SUPPRESSED', 'FAILED')),
      error_code VARCHAR(64),
      retryable BOOLEAN,
      deadline_at TIMESTAMPTZ NOT NULL,
      message_id UUID REFERENCES messages(id),
      version INTEGER NOT NULL DEFAULT 1,
      executed_version INTEGER,
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      UNIQUE (turn_id, attempt)
    );

    -- Durable dispatch bodies contain IDs only, never tokens or grants.
    CREATE TABLE ai_dispatch_outbox (
      id UUID PRIMARY KEY,
      kind VARCHAR(16) NOT NULL CHECK (kind IN ('DISPATCH', 'CANCEL', 'ACK')),
      run_id UUID NOT NULL,
      idempotency_key VARCHAR(128) NOT NULL,
      body JSONB NOT NULL,
      status VARCHAR(16) NOT NULL,
      attempts INTEGER NOT NULL DEFAULT 0,
      next_attempt_at TIMESTAMPTZ,
      last_error_code VARCHAR(64),
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      UNIQUE (kind, idempotency_key)
    );

    CREATE TABLE ai_inbound_events (
      event_id UUID PRIMARY KEY,
      kind VARCHAR(16) NOT NULL,
      run_id UUID NOT NULL,
      request_hash VARCHAR(64) NOT NULL,
      response JSONB NOT NULL,
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );

    CREATE TABLE chat_idempotency_keys (
      actor VARCHAR(64) NOT NULL,
      operation VARCHAR(64) NOT NULL,
      key VARCHAR(64) NOT NULL,
      request_hash VARCHAR(64) NOT NULL,
      response JSONB NOT NULL,
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      expires_at TIMESTAMPTZ NOT NULL CHECK (expires_at >= created_at + INTERVAL '7 days'),
      UNIQUE (actor, operation, key)
    );
  `);
};

exports.down = pgm => {
  pgm.sql(`
    -- Normal rollback is by disabling the feature flag, never deleting history.
    LOCK TABLE conversations IN ACCESS EXCLUSIVE MODE;
    DO $$ BEGIN
      IF EXISTS (SELECT 1 FROM conversations WHERE type = 'AI_CHAT') THEN
        RAISE EXCEPTION 'Cannot roll back AI chat migration while AI_CHAT conversations exist';
      END IF;
    END $$;
    DROP TABLE ai_dispatch_outbox, ai_inbound_events, chat_idempotency_keys, ai_run_projections, ai_turns;
    ALTER TABLE messages DROP COLUMN accepted_answer_turn_id, DROP COLUMN content_status, DROP COLUMN content_access_refs;
    ALTER TABLE conversations DROP COLUMN ai_owner_id, DROP COLUMN ai_lifecycle, DROP COLUMN ai_context,
      DROP COLUMN locale, DROP COLUMN version;
  `);
};
