CREATE TABLE migration_checkpoint (
  migration_id VARCHAR(100) PRIMARY KEY, source_count BIGINT NOT NULL, destination_count BIGINT NOT NULL,
  source_checksum VARCHAR(32) NOT NULL, destination_checksum VARCHAR(32) NOT NULL,
  status VARCHAR(20) NOT NULL, completed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
