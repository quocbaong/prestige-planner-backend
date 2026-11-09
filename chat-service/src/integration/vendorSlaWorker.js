const { Kafka, logLevel } = require('kafkajs');
const { database } = require('../config/dependencies');
const { recordMetrics } = require('../domain/vendorSla');
const { log } = require('../observability/logger');

let stopped = true;
let sweepTimer;
let publishTimer;
let sweepTask;
let publishTask;
let producer;
let connected = false;

async function verifyVendorSlaSchema() {
  const client = await database.connect();
  try {
    await client.query('BEGIN');
    await client.query(`SELECT c.sla_tracking_eligible, s.status, m.version
      FROM conversations c LEFT JOIN vendor_sla_trackers s ON FALSE
      LEFT JOIN vendor_sla_metrics m ON FALSE LIMIT 0`);
    const state = await client.query('SELECT activated_at FROM vendor_sla_feature_state WHERE singleton=TRUE FOR UPDATE');
    if (!state.rowCount) throw new Error('SLA feature state is missing');
    if (!state.rows[0].activated_at) {
      await client.query(`UPDATE conversations c SET sla_tracking_eligible=FALSE
        WHERE c.context_type IN ('SERVICE','BOOKING','RFP')
          AND EXISTS (SELECT 1 FROM messages m WHERE m.conversation_id=c.id)`);
      await client.query('UPDATE vendor_sla_feature_state SET activated_at=CURRENT_TIMESTAMP WHERE singleton=TRUE');
    }
    await client.query('COMMIT');
  } catch (error) { await client.query('ROLLBACK'); throw error; }
  finally { client.release(); }
}

async function sweepExpired({ runOnce = false } = {}) {
  while (!stopped || runOnce) {
    const client = await database.connect();
    let count;
    try {
      await client.query('BEGIN');
      const rows = await client.query(`WITH due AS (
        SELECT conversation_id FROM vendor_sla_trackers WHERE status='PENDING' AND deadline_at<CURRENT_TIMESTAMP
        ORDER BY deadline_at,conversation_id FOR UPDATE SKIP LOCKED LIMIT 100
      ) UPDATE vendor_sla_trackers s SET status='EXPIRED_UNANSWERED' FROM due
        WHERE s.conversation_id=due.conversation_id RETURNING s.vendor_id`);
      count = rows.rowCount;
      for (const vendorId of [...new Set(rows.rows.map(row => row.vendor_id))].sort()) await recordMetrics(client, vendorId);
      await client.query('COMMIT');
    } catch (error) { await client.query('ROLLBACK'); throw error; }
    finally { client.release(); }
    if (count < 100) break;
  }
  // Aging can change the 30-day window even when no new messages arrive.
  const vendors = await database.query('SELECT DISTINCT vendor_id FROM vendor_sla_trackers ORDER BY vendor_id');
  for (const { vendor_id: vendorId } of vendors.rows) {
    if (stopped && !runOnce) break;
    const client = await database.connect();
    try { await client.query('BEGIN'); await recordMetrics(client, vendorId); await client.query('COMMIT'); }
    catch (error) { await client.query('ROLLBACK'); throw error; }
    finally { client.release(); }
  }
}

async function publishPending() {
  if (!connected) { await producer.connect(); connected = true; }
  while (!stopped) {
    const client = await database.connect();
    let found;
    try {
      await client.query('BEGIN');
      const result = await client.query(`SELECT id, aggregate_id, payload FROM outbox_events
        WHERE status='PENDING' AND event_type='VendorChatMetricsUpdated'
        ORDER BY created_at,id FOR UPDATE SKIP LOCKED LIMIT 1`);
      found = result.rowCount > 0;
      if (found) {
        const row = result.rows[0];
        await producer.send({ topic: process.env.CHAT_EVENTS_TOPIC || 'prestige-planner.chat.events.v1',
          messages: [{ key: row.aggregate_id, value: JSON.stringify(row.payload) }] });
        await client.query("UPDATE outbox_events SET status='PUBLISHED' WHERE id=$1", [row.id]);
      }
      await client.query('COMMIT');
    } catch (error) { await client.query('ROLLBACK'); connected = false; throw error; }
    finally { client.release(); }
    if (!found) break;
  }
}

function scheduleSweep() {
  if (stopped) return;
  sweepTask = sweepExpired().catch(error => log('error', 'vendor.sla.sweep.failed', { error: error.message }))
    .finally(() => { if (!stopped) sweepTimer = setTimeout(scheduleSweep, 15 * 60 * 1000); });
}
function schedulePublish() {
  if (stopped) return;
  publishTask = publishPending().catch(error => log('error', 'vendor.sla.publish.failed', { error: error.message }))
    .finally(() => { if (!stopped) publishTimer = setTimeout(schedulePublish, 2000); });
}
function startVendorSlaWorker() {
  stopped = false;
  const brokers = (process.env.KAFKA_BROKERS || 'localhost:9092').split(',').map(s => s.trim()).filter(Boolean);
  producer = new Kafka({ clientId: 'chat-service-sla', brokers, logLevel: logLevel.ERROR }).producer({ allowAutoTopicCreation: false });
  scheduleSweep();
  schedulePublish();
}
async function stopVendorSlaWorker() {
  stopped = true;
  clearTimeout(sweepTimer); clearTimeout(publishTimer);
  await Promise.allSettled([sweepTask, publishTask].filter(Boolean));
  if (producer) await producer.disconnect();
  producer = undefined; connected = false;
}

module.exports = { verifyVendorSlaSchema, startVendorSlaWorker, stopVendorSlaWorker, sweepExpired, publishPending };
