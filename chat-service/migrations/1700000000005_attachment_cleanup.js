exports.up = pgm => {
  pgm.sql(`ALTER TABLE message_attachments ADD COLUMN storage_cleaned_at TIMESTAMPTZ;
    CREATE INDEX message_attachments_cleanup_idx ON message_attachments (created_at)
      WHERE storage_cleaned_at IS NULL;`);
};

exports.down = pgm => {
  pgm.sql('DROP INDEX message_attachments_cleanup_idx; ALTER TABLE message_attachments DROP COLUMN storage_cleaned_at');
};
