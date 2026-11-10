const { randomUUID } = require('node:crypto');

// Caller owns the transaction. The vendor lock serializes snapshots across instances.
async function recordMetrics(client, vendorId) {
  await client.query('SELECT pg_advisory_xact_lock(hashtextextended($1, 0))', [`chat-sla:${vendorId}`]);
  const result = await client.query(`WITH eligible AS (
    SELECT status, response_seconds, first_inquiry_at,
      row_number() OVER (ORDER BY first_inquiry_at DESC, conversation_id DESC) AS position
    FROM vendor_sla_trackers WHERE vendor_id=$1 AND status IN ('WITHIN_SLA','RESPONDED_LATE','EXPIRED_UNANSWERED')
  ), selected AS (
    SELECT * FROM eligible WHERE first_inquiry_at >= CURRENT_TIMESTAMP - INTERVAL '30 days' OR position <= 10
  ) SELECT COALESCE(100.0 * count(*) FILTER (WHERE status='WITHIN_SLA') / NULLIF(count(*),0), 100.0)::double precision AS rate,
    round(avg(LEAST(response_seconds,86400)) FILTER (WHERE status IN ('WITHIN_SLA','RESPONDED_LATE')) / 60.0)::integer AS average
    FROM selected`, [vendorId]);
  const { rate, average } = result.rows[0];
  const updated = await client.query(`INSERT INTO vendor_sla_metrics (vendor_id,version,response_rate,avg_response_minutes)
    VALUES ($1,1,$2,$3) ON CONFLICT (vendor_id) DO UPDATE SET version=vendor_sla_metrics.version+1,
    response_rate=EXCLUDED.response_rate, avg_response_minutes=EXCLUDED.avg_response_minutes, updated_at=CURRENT_TIMESTAMP
    WHERE vendor_sla_metrics.response_rate IS DISTINCT FROM EXCLUDED.response_rate
       OR vendor_sla_metrics.avg_response_minutes IS DISTINCT FROM EXCLUDED.avg_response_minutes
    RETURNING version`, [vendorId, rate, average]);
  if (!updated.rowCount) return { vendorId, responseRate: rate, avgResponseMinutes: average };
  const id = randomUUID();
  const payload = { eventId: id, eventType: 'VendorChatMetricsUpdated', eventVersion: 'v1',
    source: 'chat-service', payload: { vendorId, responseRate: rate, avgResponseMinutes: average, version: updated.rows[0].version } };
  await client.query(`INSERT INTO outbox_events (id,aggregate_type,aggregate_id,event_type,payload)
    VALUES ($1,'VENDOR',$2,'VendorChatMetricsUpdated',$3::jsonb)`, [id, vendorId, JSON.stringify(payload)]);
  return payload.payload;
}

module.exports = { recordMetrics };
