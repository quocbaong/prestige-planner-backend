const { randomUUID } = require('node:crypto');
const { fail } = require('./errors');
const idempotency = require('./idempotency');
const { runProjection, aiStatusEvent } = require('./projection');
const aiClient = require('./aiClient');
const authAuthorization = require('../integration/authAuthorizationClient');
const { aiDelegatedEnabled } = require('../config/environment');
const { emitToAiOwner } = require('../realtime/realtime');

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const terminal = new Set(['SUCCEEDED', 'FAILED', 'CANCELLED', 'EXPIRED']);
function invalid() { throw fail(422, 'AI_INPUT_INVALID', 'Invalid AI request'); }
function actorFor(req) {
  const actor = req.auth?.userId;
  if (typeof actor !== 'string' || !actor || actor.length > 64) throw fail(401, 'AUTHENTICATION_REQUIRED', 'Authentication required');
  return actor;
}
function ids(req) {
  if (!uuid.test(req.params.id) || !uuid.test(req.params.runId)) invalid();
  return [req.params.id.toLowerCase(), req.params.runId.toLowerCase()];
}
function bodyFor(body) {
  if (!body || typeof body !== 'object' || Array.isArray(body) || Object.keys(body).length !== 1 ||
      !Number.isSafeInteger(body.expectedVersion) || body.expectedVersion < 1) invalid();
  return { expectedVersion: body.expectedVersion };
}
async function owner(client, id, actor, lock) {
  const result = await client.query(`SELECT c.*, p.role AS participant_role FROM conversations c JOIN conversation_participants p ON p.conversation_id=c.id
    WHERE c.id=$1 AND c.type='AI_CHAT' AND c.ai_owner_id=$2 AND p.user_id=$2 AND p.left_at IS NULL${lock ? ' FOR UPDATE OF c' : ''}`, [id, actor]);
  if (!result.rowCount) throw fail(404, 'RESOURCE_NOT_FOUND', 'Resource not found');
  return result.rows[0];
}
async function getRun(client, id, runId, lock = false) {
  const result = await client.query(`SELECT p.*, t.conversation_id, t.source_message_id, t.current_run_id, t.accepted_message_id, t.status AS turn_status, (SELECT body->>'authorizationRef' FROM ai_dispatch_outbox WHERE run_id=p.id AND kind='DISPATCH' LIMIT 1) AS authorization_ref
    FROM ai_run_projections p JOIN ai_turns t ON t.id=p.turn_id WHERE p.id=$1 AND t.conversation_id=$2${lock ? ' FOR UPDATE OF t, p' : ''}`, [runId, id]);
  if (!result.rowCount) throw fail(404, 'RESOURCE_NOT_FOUND', 'Resource not found');
  return result.rows[0];
}
async function cancelRunInTransaction(client, run) {
  const runId = run.id;
  const updated = await client.query("UPDATE ai_run_projections SET execution_status='CANCELLED', delivery_status='SUPPRESSED', error_code='AI_CANCELLED', retryable=false, version=version+1, updated_at=NOW() WHERE id=$1 RETURNING *", [runId]);
  await client.query("UPDATE ai_turns SET status='CANCELLED', version=version+1, updated_at=NOW() WHERE id=$1 AND current_run_id=$2", [run.turn_id, runId]);
  await client.query("INSERT INTO ai_dispatch_outbox (id,kind,run_id,idempotency_key,body,status) VALUES ($1,'CANCEL',$2,$3,$4::jsonb,'PENDING')", [randomUUID(), runId, `chat-cancel:${runId}`, JSON.stringify({ expectedVersion: run.executed_version || 1, reason: 'AI_CANCELLED' })]);
  return runProjection(updated.rows[0]);
}
async function cancelActiveRun(database, id, actor, { emit = emitToAiOwner, authorizationClient = authAuthorization } = {}) {
  const client = await database.connect();
  let run, response;
  try {
    await client.query('BEGIN');
    await owner(client, id, actor, true);
    const active = await client.query("SELECT current_run_id FROM ai_turns WHERE conversation_id=$1 AND status IN ('QUEUED','RUNNING') FOR UPDATE", [id]);
    if (active.rowCount) {
      run = await getRun(client, id, active.rows[0].current_run_id, true);
      if (!terminal.has(run.execution_status) && !run.accepted_message_id && run.delivery_status !== 'COMMITTED') response = await cancelRunInTransaction(client, run);
    }
    await client.query('COMMIT');
  } catch (error) { await client.query('ROLLBACK'); throw error; } finally { client.release(); }
  if (response) {
    if (run.authorization_ref) await authAuthorization.revokeRun(run.authorization_ref, run.id, authorizationClient);
    Promise.resolve().then(() => emit(id, 'ai:status', aiStatusEvent(id, response))).catch(() => {});
  }
}
function registerRunActions(router, { database, enabled, quotaClient = aiClient, emit = emitToAiOwner, delegatedEnabled = aiDelegatedEnabled, authorizationClient = authAuthorization }) {
  const route = fn => (req, res, next) => Promise.resolve(fn(req, res)).catch(error => {
    if (error.retryAfter !== undefined) res.set('Retry-After', String(error.retryAfter));
    next(error);
  });
  const path = '/conversations/:id/ai-runs/:runId';
  router.get(path, route(async (req, res) => {
    const actor = actorFor(req), [id, runId] = ids(req);
    await owner(database, id, actor, false);
    res.json(runProjection(await getRun(database, id, runId)));
  }));
  for (const action of ['retry', 'cancel']) router.post(`${path}/${action}`, route(async (req, res) => {
    const actor = actorFor(req), [id, runId] = ids(req);
    const key = idempotency.validateKey(req.get('Idempotency-Key'));
    const body = bodyFor(req.body), hash = idempotency.hashBody({ runId, ...body });
    const operation = `ai-${action}`;
    const client = await database.connect();
    let response, changed = false, authorizationRef = null, newId, deadlineAt, preflightQuota = false, revokeRef = null, committed = false;
    try {
      if (action === 'retry' && delegatedEnabled) {
        const conversation = await owner(client, id, actor, false);
        if (conversation.participant_role === 'ATTENDEE') {
          const prior = await client.query('SELECT request_hash, response FROM chat_idempotency_keys WHERE actor=$1 AND operation=$2 AND key=$3 AND expires_at > NOW()', [actor, operation, key]);
          if (!prior.rowCount) {
            const run = await getRun(client, id, runId);
            if (!enabled()) throw fail(503, 'AI_DISABLED', 'AI chat is disabled');
            if (run.version !== body.expectedVersion) throw fail(409, 'VERSION_CONFLICT', 'Run version has changed');
            if (!['FAILED', 'EXPIRED'].includes(run.execution_status) || !run.retryable || run.accepted_message_id || run.current_run_id !== run.id) throw fail(409, 'AI_RETRY_NOT_ALLOWED', 'Run cannot be retried');
            if (conversation.ai_lifecycle === 'ARCHIVED') throw fail(409, 'CONVERSATION_ARCHIVED', 'Conversation is archived');
            const active = await client.query("SELECT 1 FROM ai_turns WHERE conversation_id=$1 AND status IN ('QUEUED','RUNNING') LIMIT 1", [id]);
            if (active.rowCount) throw fail(409, 'AI_TURN_IN_PROGRESS', 'An AI turn is in progress');
            let quota;
            try { quota = await quotaClient.checkQuota(actor); } catch { throw fail(503, 'AI_DISABLED', 'AI chat is unavailable'); }
            if (!quota.allowed) throw Object.assign(fail(429, quota.code, 'AI quota exceeded'), { details: [{ field: 'quota', reason: quota.reason }], retryAfter: quota.retryAfterSeconds });
            preflightQuota = true; newId = randomUUID(); deadlineAt = new Date(Date.now() + 90000).toISOString();
            try { ({ authorizationRef } = await authorizationClient.register({ userToken: req.headers.authorization?.replace(/^Bearer\s+/i, ''), runId: newId, deadlineAt })); }
            catch { throw fail(503, 'AI_AUTHORIZATION_UNAVAILABLE', 'AI authorization is unavailable'); }
          }
        }
      }
      await client.query('BEGIN');
      const conversation = await owner(client, id, actor, true);
      const run = await getRun(client, id, runId, true);
      response = await idempotency.lookup(client, actor, operation, key, hash);
      if (response && action === 'cancel') response = runProjection(run);
      if (!response) {
        if (action === 'retry' && !enabled()) throw fail(503, 'AI_DISABLED', 'AI chat is disabled');
        if (action === 'cancel' && (run.accepted_message_id || run.delivery_status === 'COMMITTED')) throw fail(409, 'AI_RESULT_ALREADY_COMMITTED', 'AI result already committed');
        if (run.version !== body.expectedVersion) throw fail(409, 'VERSION_CONFLICT', 'Run version has changed');
        if (action === 'cancel' && terminal.has(run.execution_status)) response = runProjection(run);
        else {
          if (action === 'retry') {
            if (!['FAILED', 'EXPIRED'].includes(run.execution_status) || !run.retryable || run.accepted_message_id || run.current_run_id !== run.id) throw fail(409, 'AI_RETRY_NOT_ALLOWED', 'Run cannot be retried');
            if (delegatedEnabled && conversation.participant_role === 'ATTENDEE' && !authorizationRef) throw fail(503, 'AI_AUTHORIZATION_UNAVAILABLE', 'AI authorization is unavailable');
            const active = await client.query("SELECT 1 FROM ai_turns WHERE conversation_id=$1 AND status IN ('QUEUED','RUNNING') LIMIT 1", [id]);
            if (active.rowCount) throw fail(409, 'AI_TURN_IN_PROGRESS', 'An AI turn is in progress');
            if (conversation.ai_lifecycle === 'ARCHIVED') throw fail(409, 'CONVERSATION_ARCHIVED', 'Conversation is archived');
            let quota;
            try { quota = preflightQuota ? { allowed: true } : await quotaClient.checkQuota(actor); } catch (_) { throw fail(503, 'AI_DISABLED', 'AI chat is unavailable'); }
            if (!quota.allowed) throw Object.assign(fail(429, quota.code, 'AI quota exceeded'), { details: [{ field: 'quota', reason: quota.reason }], retryAfter: quota.retryAfterSeconds });
            newId ||= randomUUID(); const attempt = run.attempt + 1;
            const inserted = await client.query("INSERT INTO ai_run_projections (id,turn_id,attempt,retry_of_run_id,execution_status,delivery_status,version,deadline_at) VALUES ($1,$2,$3,$4,'QUEUED','PENDING',1,COALESCE($5::timestamptz,NOW()+INTERVAL '90 seconds')) RETURNING *", [newId, run.turn_id, attempt, run.id, deadlineAt || null]);
            await client.query("UPDATE ai_turns SET current_run_id=$2, status='QUEUED', version=version+1, updated_at=NOW() WHERE id=$1", [run.turn_id, newId]);
            const context = conversation.ai_context;
            const dispatch = { schemaVersion: 1, runId: newId, turnId: run.turn_id, attempt, conversationId: id, sourceMessageId: run.source_message_id, requesterRef: actor, feature: 'AI_CHAT', contextRefs: context ? [context] : [], authorizationMode: authorizationRef ? 'DELEGATED' : 'PUBLIC_RAG', authorizationRef, deadlineAt: new Date(inserted.rows[0].deadline_at).toISOString(), promptConfigRef: 'chat:v1', correlationId: req.correlationId, causationId: run.source_message_id };
            await client.query("INSERT INTO ai_dispatch_outbox (id,kind,run_id,idempotency_key,body,status) VALUES ($1,'DISPATCH',$2,$3,$4::jsonb,'PENDING')", [randomUUID(), newId, `chat-run:${newId}`, JSON.stringify(dispatch)]);
            response = runProjection(inserted.rows[0]);
          } else {
            response = await cancelRunInTransaction(client, run);
            revokeRef = run.authorization_ref;
          }
          changed = true;
        }
        await idempotency.store(client, actor, operation, key, hash, response);
      }
      await client.query('COMMIT'); committed = true;
    } catch (error) { await client.query('ROLLBACK'); throw error; } finally { client.release(); if (authorizationRef && (!committed || !changed)) await authAuthorization.revokeRun(authorizationRef, newId, authorizationClient); }
    if (revokeRef) await authAuthorization.revokeRun(revokeRef, runId, authorizationClient);
    if (changed) Promise.resolve().then(() => emit(id, 'ai:status', aiStatusEvent(id, response))).catch(() => {});
    // API §1: an async 202 carries Location = the public GET of the new run. Relative to the router's mount
    // (/api/v1/chat), which the Gateway forwards unchanged, so it holds behind any host or proxy.
    if (action === 'retry') res.set('Location', `${req.baseUrl}/conversations/${id}/ai-runs/${response.id}`);
    res.status(action === 'retry' ? 202 : 200).json(response);
  }));
}
module.exports = { registerRunActions, cancelActiveRun };
