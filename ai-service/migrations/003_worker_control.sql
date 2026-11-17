ALTER TABLE ai_runs ADD COLUMN cancel_requested_at TIMESTAMPTZ;

CREATE TABLE ai_worker_capacity (
    worker_id TEXT PRIMARY KEY,
    heartbeat_at TIMESTAMPTZ NOT NULL,
    capacity INTEGER NOT NULL,
    in_flight INTEGER NOT NULL
);
