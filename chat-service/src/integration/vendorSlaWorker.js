const { database } = require('../config/dependencies');
const { recordMetrics } = require('../domain/vendorSla');
const { log } = require('../observability/logger');

let stopped = true;
let sweepTimer;
let sweepTask;

async function verifyVendorSlaSchema() {
  const client = await database.connect();
  try {
    await client.query('BEGIN');
    await client.query(`SELECT c.sla_tracking_eligible, s.status, m.version
      FROM conversations c LEFT JOIN vendor_sla_trackers s ON FALSE
      LEFT JOIN vendor_sla_metrics m ON FALSE WHERE c.type='HUMAN_CHAT' LIMIT 0`);
    const state = await client.query('SELECT activated_at FROM vendor_sla_feature_state WHERE singleton=TRUE FOR UPDATE');
    if (!state.rowCount) throw new Error('SLA feature state is missing');
    if (!state.rows[0].activated_at) {
      await client.query(`UPDATE conversations c SET sla_tracking_eligible=FALSE
        WHERE c.type='HUMAN_CHAT' AND c.context_type IN ('SERVICE','BOOKING','RFP')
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
        SELECT s.conversation_id FROM vendor_sla_trackers s JOIN conversations c ON c.id=s.conversation_id
        WHERE c.type='HUMAN_CHAT' AND s.status='PENDING' AND s.deadline_at<CURRENT_TIMESTAMP
        ORDER BY s.deadline_at,s.conversation_id FOR UPDATE OF s SKIP LOCKED LIMIT 100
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
  const vendors = await database.query("SELECT DISTINCT s.vendor_id FROM vendor_sla_trackers s JOIN conversations c ON c.id=s.conversation_id WHERE c.type='HUMAN_CHAT' ORDER BY s.vendor_id");
  for (const { vendor_id: vendorId } of vendors.rows) {
    if (stopped && !runOnce) break;
    const client = await database.connect();
    try { await client.query('BEGIN'); await recordMetrics(client, vendorId); await client.query('COMMIT'); }
    catch (error) { await client.query('ROLLBACK'); throw error; }
    finally { client.release(); }
  }
}

function scheduleSweep() {
  if (stopped) return;
  sweepTask = sweepExpired().catch(error => log('error', 'vendor.sla.sweep.failed', { error: error.message }))
    .finally(() => { if (!stopped) sweepTimer = setTimeout(scheduleSweep, 15 * 60 * 1000); });
}
function startVendorSlaWorker() {
  stopped = false;
  scheduleSweep();
}
async function stopVendorSlaWorker() {
  stopped = true;
  clearTimeout(sweepTimer);
  if (sweepTask) await sweepTask;
}

module.exports = { verifyVendorSlaSchema, startVendorSlaWorker, stopVendorSlaWorker, sweepExpired };
