ALTER TABLE ai_usage_events ADD COLUMN reasoning_tokens BIGINT NOT NULL DEFAULT 0 CHECK (reasoning_tokens >= 0);
DO $$
DECLARE
    constraint_name name;
BEGIN
    SELECT c.conname INTO STRICT constraint_name
    FROM pg_constraint AS c
    WHERE c.conrelid = 'ai_usage_events'::regclass
      AND c.contype = 'u'
      AND ARRAY(
          SELECT a.attname::text
          FROM unnest(c.conkey) WITH ORDINALITY AS key_column(attnum, position)
          JOIN pg_attribute AS a
            ON a.attrelid = c.conrelid AND a.attnum = key_column.attnum
          ORDER BY key_column.position
      ) = ARRAY['provider_request_ref', 'run_id', 'execution_attempt'];

    EXECUTE format('ALTER TABLE ai_usage_events DROP CONSTRAINT %I', constraint_name);
END $$;
ALTER TABLE ai_usage_events ADD CONSTRAINT ai_usage_events_request_attempt_key UNIQUE (provider_request_ref, execution_attempt);
CREATE TABLE ai_quota_runs (
    run_id UUID PRIMARY KEY REFERENCES ai_runs(id),
    requester_ref TEXT NOT NULL,
    started_at TIMESTAMPTZ NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE
);
CREATE INDEX ai_quota_runs_requester_started_idx ON ai_quota_runs (requester_ref, started_at);
