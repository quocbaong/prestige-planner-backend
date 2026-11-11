exports.up = pgm => {
  pgm.sql(`ALTER TABLE conversations ADD COLUMN event_reply_after_seq BIGINT NOT NULL DEFAULT 0;
    ALTER TABLE conversation_participants ADD COLUMN registration_code VARCHAR(64);
    CREATE UNIQUE INDEX conversations_event_attendee_unique
    ON conversations (context_id, initiator_id) WHERE context_type = 'EVENT'`);
};

exports.down = pgm => {
  pgm.sql('DROP INDEX conversations_event_attendee_unique; ALTER TABLE conversation_participants DROP COLUMN registration_code; ALTER TABLE conversations DROP COLUMN event_reply_after_seq');
};
