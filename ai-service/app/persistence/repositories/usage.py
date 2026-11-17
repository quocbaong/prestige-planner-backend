"""Read aggregated usage without exposing request content or identities."""


def my_usage(connection, user_id, start, end):
    values = connection.execute("""
        SELECT COALESCE(sum(e.estimated_cost), 0), COALESCE(sum(e.settled_cost), 0),
               count(*) FILTER (WHERE e.state = 'unreported'),
               COALESCE(sum(e.input_tokens), 0), COALESCE(sum(e.output_tokens), 0)
        FROM ai_usage_events e JOIN ai_runs r ON r.id = e.run_id
        WHERE r.requester_ref = %s AND e.created_at >= %s AND e.created_at < %s
    """, (user_id, start, end)).fetchone()
    count = connection.execute("""
        SELECT count(*) FROM ai_quota_runs
        WHERE requester_ref = %s AND started_at >= %s AND started_at < %s
    """, (user_id, start, end)).fetchone()[0]
    return values, count


def aggregates(connection, start, end, feature, provider, offset, limit=50):
    return connection.execute("""
        SELECT r.feature, COALESCE(r.provider, ''),
               COALESCE(sum(e.estimated_cost), 0), COALESCE(sum(e.settled_cost), 0),
               count(*) FILTER (WHERE e.state = 'unreported'), count(*),
               COALESCE(sum(e.input_tokens), 0), COALESCE(sum(e.output_tokens), 0)
        FROM ai_usage_events e JOIN ai_runs r ON r.id = e.run_id
        WHERE e.created_at >= %s AND e.created_at < %s
          AND (%s::text IS NULL OR r.feature = %s)
          AND (%s::text IS NULL OR r.provider = %s)
        GROUP BY r.feature, r.provider ORDER BY r.feature, r.provider NULLS FIRST
        LIMIT %s OFFSET %s
    """, (start, end, feature, feature, provider, provider, limit + 1, offset)).fetchall()
