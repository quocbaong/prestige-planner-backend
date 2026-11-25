"""Hash-only tool call audit; never accept payloads for persistence."""
import hashlib
import json
from uuid import uuid4

from app.persistence.db import transaction


def digest(value):
    encoded = json.dumps(value, sort_keys=True, ensure_ascii=False, separators=(",", ":"))
    return hashlib.sha256(encoded.encode("utf-8")).hexdigest()


class ToolAudit:
    def __init__(self, pool):
        self.pool = pool

    def count_for_run(self, run_id):
        with transaction(self.pool) as conn:
            return conn.execute(
                "SELECT count(*) FROM ai_tool_calls WHERE run_id = %s", (run_id,)
            ).fetchone()[0]

    def record(self, run_id, execution_attempt, tool, argument_hash, result_hash,
               status, error_code, latency_ms):
        with transaction(self.pool) as conn:
            conn.execute(
                """INSERT INTO ai_tool_calls
                (id, run_id, execution_attempt, tool, argument_hash, result_hash,
                 status, error_code, latency_ms) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s)""",
                (uuid4(), run_id, execution_attempt, tool, argument_hash, result_hash,
                 status, error_code, latency_ms),
            )
