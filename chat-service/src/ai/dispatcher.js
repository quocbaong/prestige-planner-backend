const { database } = require('../config/dependencies');
const { aiInternalUrl } = require('../config/environment');
const { getServiceToken } = require('../integration/serviceTokenClient');
const { emitToAiOwner } = require('../realtime/realtime');
const { log } = require('../observability/logger');
const { runProjection, aiStatusEvent } = require('./projection');

const leaseMs = 30000;
const maxDeliveryAgeMs = 7 * 24 * 60 * 60 * 1000;
let stopped = true;
let timer;
let task;

function createDispatcher({ db = database, fetchImpl = fetch, token = getServiceToken,
  emit = emitToAiOwner, now = Date.now, random = Math.random, baseUrl = aiInternalUrl } = {}) {
  async function transaction(fn) {
    const client = await db.connect();
    try {
      await client.query('BEGIN');
      const result = await fn(client);
      await client.query('COMMIT');
      return result;
    } catch (error) {
      await client.query('ROLLBACK');
      throw error;
    } finally { client.release(); }
  }

  async function claim() {
    return transaction(async client => {
      const result = await client.query(`SELECT o.*, p.deadline_at, p.version AS projection_version,
        p.execution_status, t.current_run_id FROM ai_dispatch_outbox o
        LEFT JOIN ai_run_projections p ON p.id=o.run_id LEFT JOIN ai_turns t ON t.id=p.turn_id
        WHERE ((o.status='PENDING' AND (o.next_attempt_at IS NULL OR o.next_attempt_at <= NOW()))
          OR (o.status='IN_FLIGHT' AND o.next_attempt_at <= NOW()))
        ORDER BY o.created_at,o.id FOR UPDATE OF o SKIP LOCKED LIMIT 1`);
      if (!result.rowCount) return null;
      const row = result.rows[0];
      const updated = await client.query(`UPDATE ai_dispatch_outbox SET status='IN_FLIGHT', attempts=attempts+1,
        next_attempt_at=NOW()+($2 * INTERVAL '1 millisecond'), updated_at=NOW() WHERE id=$1 RETURNING attempts`, [row.id, leaseMs]);
      return { ...row, attempts: updated.rows[0].attempts };
    });
  }

  async function finish(row, outcome, code) {
    const event = await transaction(async client => {
      const locked = await client.query("SELECT id FROM ai_dispatch_outbox WHERE id=$1 AND status='IN_FLIGHT' AND attempts=$2 FOR UPDATE", [row.id, row.attempts]);
      if (!locked.rowCount) return null;
      let eventRow;
      if (outcome === 'expired' || outcome === 'conflict') {
        const status = outcome === 'expired' ? 'EXPIRED' : 'FAILED';
        const errorCode = outcome === 'expired' ? 'AI_TIMEOUT' : 'AI_PROVIDER_UNAVAILABLE';
        const result = await client.query(`UPDATE ai_run_projections p SET execution_status=$3, delivery_status='SUPPRESSED',
          error_code=$4, retryable=$5, version=p.version+1, updated_at=NOW()
          FROM ai_turns t WHERE p.id=$1 AND p.version=$2 AND p.turn_id=t.id AND t.current_run_id=p.id
          AND p.execution_status IN ('QUEUED','RUNNING') RETURNING p.*, t.conversation_id`,
        [row.run_id, row.projection_version, status, errorCode, outcome === 'expired']);
        if (result.rowCount) {
          eventRow = result.rows[0];
          await client.query("UPDATE ai_turns SET status=$2, version=version+1, updated_at=NOW() WHERE id=$1 AND current_run_id=$3", [eventRow.turn_id, status, row.run_id]);
        }
      }
      if (outcome === 'sent' && row.kind === 'DISPATCH') {
        await client.query('UPDATE ai_run_projections SET dispatched_at=COALESCE(dispatched_at,NOW()) WHERE id=$1', [row.run_id]);
      }
      let retry = outcome === 'retry' || (outcome === 'expired' && !eventRow);
      const remaining = new Date(row.created_at).getTime() + maxDeliveryAgeMs - now();
      if (retry && remaining <= 0) { retry = false; outcome = 'failed'; code = 'AI_OUTBOX_EXPIRED'; }
      const delay = Math.min(remaining, Math.min(60000, 1000 * (2 ** Math.min(row.attempts - 1, 6))) * (0.5 + random()));
      await client.query(`UPDATE ai_dispatch_outbox SET status=$3, last_error_code=$4,
        next_attempt_at=CASE WHEN $5::boolean THEN NOW()+($6 * INTERVAL '1 millisecond') ELSE NULL END,
        updated_at=NOW() WHERE id=$1 AND attempts=$2`,
      [row.id, row.attempts, retry ? 'PENDING' : ['auth', 'failed', 'conflict'].includes(outcome) ? 'FAILED' : 'SENT', code || null, retry, delay]);
      return eventRow;
    });
    if (event) {
      await emit(event.conversation_id, 'ai:status', aiStatusEvent(event.conversation_id, runProjection(event)));
    }
  }

  async function processOne() {
    const row = await claim();
    if (!row) return false;
    const expired = () => row.kind === 'DISPATCH' && new Date(row.deadline_at).getTime() <= now();
    if (row.kind === 'DISPATCH' && (!row.deadline_at || row.current_run_id !== row.run_id || !['QUEUED', 'RUNNING'].includes(row.execution_status))) {
      await finish(row, 'obsolete', 'AI_OUTBOX_OBSOLETE'); return true;
    }
    if (expired()) { await finish(row, 'expired'); return true; }
    if (new Date(row.created_at).getTime() + maxDeliveryAgeMs <= now()) {
      await finish(row, 'failed', 'AI_OUTBOX_EXPIRED'); return true;
    }
    let response;
    try {
      const jwt = await token('ai-service');
      if (expired()) { await finish(row, 'expired'); return true; }
      if (new Date(row.created_at).getTime() + maxDeliveryAgeMs <= now()) {
        await finish(row, 'failed', 'AI_OUTBOX_EXPIRED'); return true;
      }
      const suffix = row.kind === 'DISPATCH' ? '' : `/${encodeURIComponent(row.run_id)}/${row.kind.toLowerCase()}`;
      response = await fetchImpl(new URL(`/internal/v1/runs${suffix}`, baseUrl), {
        method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${jwt}`,
          'Idempotency-Key': row.kind === 'DISPATCH' ? `chat-run:${row.run_id}` : row.idempotency_key },
        body: JSON.stringify(row.body), signal: AbortSignal.timeout(5000)
      });
      if (row.kind === 'CANCEL' && response.status === 409) {
        const state = await fetchImpl(new URL(`/internal/v1/runs/${encodeURIComponent(row.run_id)}`, baseUrl), {
          method: 'GET', headers: { Authorization: `Bearer ${jwt}` }, signal: AbortSignal.timeout(5000)
        });
        if (state.status >= 200 && state.status < 300) {
          const current = await state.json();
          if (!Number.isSafeInteger(current.executionVersion) || current.executionVersion < 1) throw new Error('invalid run version');
          const body = { ...row.body, expectedVersion: current.executionVersion };
          const saved = await transaction(client => client.query(`UPDATE ai_dispatch_outbox SET body=$3::jsonb, updated_at=NOW()
            WHERE id=$1 AND status='IN_FLIGHT' AND attempts=$2 RETURNING id`, [row.id, row.attempts, JSON.stringify(body)]));
          if (!saved.rowCount) return true;
          response = await fetchImpl(new URL(`/internal/v1/runs${suffix}`, baseUrl), {
            method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${jwt}`,
              'Idempotency-Key': row.idempotency_key }, body: JSON.stringify(body), signal: AbortSignal.timeout(5000)
          });
        } else response = state;
      }
    } catch {
      await finish(row, 'retry', 'AI_PROVIDER_UNAVAILABLE');
      return true;
    }
    if (response.status === 401 || response.status === 403) {
      await finish(row, 'auth', 'AI_SERVICE_AUTH_FAILED');
      return 'auth';
    }
    if (response.status === 409 && row.kind === 'DISPATCH') await finish(row, 'conflict', 'AI_PROVIDER_UNAVAILABLE');
    else if (response.status >= 200 && response.status < 300) await finish(row, 'sent');
    else if (response.status === 429 || (response.status >= 500 && response.status < 600)) await finish(row, 'retry', 'AI_PROVIDER_UNAVAILABLE');
    else await finish(row, 'failed', 'AI_REQUEST_REJECTED');
    return true;
  }
  return { processOne };
}

function schedule() {
  if (stopped) return;
  task = createDispatcher().processOne().then(result => {
    if (result === 'auth') { stopped = true; log('error', 'ai.dispatch.auth_failed'); }
  }).catch(() => log('error', 'ai.dispatch.failed'))
    .finally(() => { if (!stopped) { timer = setTimeout(schedule, 2000); timer.unref(); } });
}
function startAiDispatcher() { if (stopped) { stopped = false; schedule(); } }
async function stopAiDispatcher() { stopped = true; clearTimeout(timer); if (task) await task; }

module.exports = { createDispatcher, startAiDispatcher, stopAiDispatcher };
