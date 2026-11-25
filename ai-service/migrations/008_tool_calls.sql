CREATE TABLE ai_tool_calls (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES ai_runs(id),
    execution_attempt INTEGER NOT NULL CHECK (execution_attempt > 0),
    tool TEXT NOT NULL,
    argument_hash TEXT NOT NULL CHECK (argument_hash ~ '^[0-9a-f]{64}$'),
    result_hash TEXT NOT NULL CHECK (result_hash ~ '^[0-9a-f]{64}$'),
    status TEXT NOT NULL CHECK (status IN ('OK','NOT_FOUND','UNAVAILABLE','REJECTED','REVOKED')),
    error_code TEXT,
    latency_ms INTEGER NOT NULL CHECK (latency_ms >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ai_tool_calls_run_idx ON ai_tool_calls (run_id, execution_attempt);
