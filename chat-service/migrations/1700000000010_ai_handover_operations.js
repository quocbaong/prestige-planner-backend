exports.up = pgm => {
  pgm.sql(`CREATE TABLE ai_handover_operations (
    id uuid PRIMARY KEY, caller_id text NOT NULL, idempotency_key text NOT NULL, request_hash text NOT NULL,
    source_conversation_id uuid NOT NULL, event_id uuid NOT NULL, topic text NOT NULL,
    target_conversation_id uuid, target_message_id uuid, client_message_id uuid NOT NULL,
    status text NOT NULL CHECK (status IN ('PENDING','CONVERSATION_CREATED','DELIVERED','FAILED')),
    error_code text, version integer NOT NULL DEFAULT 1, created_at timestamptz NOT NULL DEFAULT NOW(),
    updated_at timestamptz NOT NULL DEFAULT NOW(), UNIQUE (caller_id, idempotency_key)
  )`);
};
exports.down = pgm => pgm.sql('DROP TABLE ai_handover_operations');
