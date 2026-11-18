const { database } = require('../config/dependencies');
const { aiInternalUrl } = require('../config/environment');
const { getServiceToken } = require('../integration/serviceTokenClient');
const { emitToAiOwner } = require('../realtime/realtime');
const { log } = require('../observability/logger');
const { startAiDispatcher } = require('./dispatcher');
const { runProjection, aiStatusEvent } = require('./projection');

const intervalMs = 60000;
const graceMs = 10000;
const staleMs = 60000;
let stopped = true;
let timer;
let task;

function createReconciler({ db = database, fetchImpl = fetch, token = getServiceToken,
  emit = emitToAiOwner, now = Date.now, baseUrl = aiInternalUrl } = {}) {
  async function apply(row, state, expired) {
    const client = await db.connect();
    let changed;
    try {
      await client.query('BEGIN');
      const found = await client.query(`SELECT p.*, t.conversation_id, t.current_run_id
        FROM ai_run_projections p JOIN ai_turns t ON t.id=p.turn_id
        WHERE p.id=$1 FOR UPDATE OF t,p`, [row.id]);
      const current = found.rows[0];
      if (current && current.current_run_id === current.id && ['QUEUED', 'RUNNING'].includes(current.execution_status)) {
        if (expired && new Date(current.deadline_at).getTime() + graceMs <= now()) {
          const updated = await client.query(`UPDATE ai_run_projections SET execution_status='EXPIRED',
            delivery_status='SUPPRESSED', error_code='AI_TIMEOUT', retryable=true, version=version+1,
            updated_at=NOW() WHERE id=$1 RETURNING *`, [current.id]);
          await client.query("UPDATE ai_turns SET status='EXPIRED', version=version+1, updated_at=NOW() WHERE id=$1 AND current_run_id=$2", [current.turn_id, current.id]);
          changed = { ...current, ...updated.rows[0] };
        } else if (!expired && current.execution_status === 'QUEUED' && state?.executionStatus === 'RUNNING' &&
          Number.isSafeInteger(state.executionVersion) && state.executionVersion > (current.executed_version || 0)) {
          const updated = await client.query("UPDATE ai_run_projections SET execution_status='RUNNING', executed_version=$2, version=version+1, updated_at=NOW() WHERE id=$1 RETURNING *", [current.id, state.executionVersion]);
          await client.query("UPDATE ai_turns SET status='RUNNING', version=version+1, updated_at=NOW() WHERE id=$1", [current.turn_id]);
          changed = { ...current, ...updated.rows[0] };
        }
      }
      await client.query('COMMIT');
    } catch (error) { await client.query('ROLLBACK'); throw error; } finally { client.release(); }
    if (changed) await emit(changed.conversation_id, 'ai:status', aiStatusEvent(changed.conversation_id, runProjection(changed)));
  }

  async function sweep() {
    await db.query(`UPDATE ai_dispatch_outbox SET status='PENDING', next_attempt_at=NOW(), updated_at=NOW()
      WHERE kind='ACK' AND status='FAILED' AND created_at > NOW()-INTERVAL '7 days'
      AND updated_at <= NOW()-INTERVAL '1 minute'`);
    const candidates = await db.query(`SELECT p.id, p.deadline_at FROM ai_run_projections p
      JOIN ai_turns t ON t.id=p.turn_id AND t.current_run_id=p.id
      WHERE p.execution_status IN ('QUEUED','RUNNING') AND
      (p.deadline_at <= NOW()-($1 * INTERVAL '1 millisecond') OR p.updated_at <= NOW()-($2 * INTERVAL '1 millisecond'))
      ORDER BY p.deadline_at, p.id LIMIT 100`, [graceMs, staleMs]);
    for (const row of candidates.rows) {
      let state;
      try {
        const jwt = await token('ai-service');
        const response = await fetchImpl(new URL(`/internal/v1/runs/${encodeURIComponent(row.id)}`, baseUrl), {
          method: 'GET', headers: { Authorization: `Bearer ${jwt}` }, signal: AbortSignal.timeout(5000)
        });
        if (response.ok) {
          const result = await response.json();
          if (result.runId === row.id) state = result;
        }
      } catch { /* Deadline recovery must also work when AI is unavailable. */ }
      const expired = new Date(row.deadline_at).getTime() + graceMs <= now();
      try { await apply(row, state, expired); } catch { log('error', 'ai.reconcile.run_failed', { runId: row.id }); }
    }
  }
  return { sweep };
}

function schedule() {
  if (stopped) return;
  startAiDispatcher();
  task = createReconciler().sweep().catch(() => log('error', 'ai.reconcile.failed'))
    .finally(() => { if (!stopped) { timer = setTimeout(schedule, intervalMs); timer.unref(); } });
}
function startAiReconciler() { if (stopped) { stopped = false; schedule(); } }
async function stopAiReconciler() { stopped = true; clearTimeout(timer); if (task) await task; }

module.exports = { createReconciler, startAiReconciler, stopAiReconciler };
