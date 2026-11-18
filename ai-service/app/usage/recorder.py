"""Persist usage within the caller's transaction."""
from uuid import uuid4


def record(connection, *, provider_request_ref, run_id, execution_attempt, pricing_version,
           estimated_cost, state, input_tokens=0, output_tokens=0, reasoning_tokens=0,
           cached_input_tokens=0, settled_cost=None):
    if state not in {"estimated", "settled", "unreported"}:
        raise ValueError("invalid usage state")
    if (state == "settled") != (settled_cost is not None):
        raise ValueError("settled cost must be present only for settled usage")
    return connection.execute("""
        INSERT INTO ai_usage_events
          (id, provider_request_ref, run_id, execution_attempt, pricing_version,
           input_tokens, output_tokens, reasoning_tokens, cached_input_tokens,
           estimated_cost, settled_cost, state)
        VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)
        ON CONFLICT (provider_request_ref, execution_attempt) DO UPDATE SET
          input_tokens=EXCLUDED.input_tokens, output_tokens=EXCLUDED.output_tokens,
          reasoning_tokens=EXCLUDED.reasoning_tokens,
          cached_input_tokens=EXCLUDED.cached_input_tokens,
          settled_cost=EXCLUDED.settled_cost, state=EXCLUDED.state, updated_at=now()
        WHERE ai_usage_events.state <> 'settled'
          AND ai_usage_events.run_id=EXCLUDED.run_id
          AND ai_usage_events.pricing_version=EXCLUDED.pricing_version
        RETURNING id
    """, (uuid4(), provider_request_ref, run_id, execution_attempt, pricing_version,
          input_tokens, output_tokens, reasoning_tokens, cached_input_tokens,
          estimated_cost, settled_cost, state)).fetchone()
