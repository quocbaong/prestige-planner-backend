const { randomUUID } = require('node:crypto');
const { fail } = require('./errors');
const { runProjection } = require('./projection');
const { aiDelegatedEnabled } = require('../config/environment');
const authAuthorization = require('../integration/authAuthorizationClient');
const columns = 'id, conversation_id, seq, sender_id, sender_role, client_message_id, kind, body, payload, moderation_status, created_at';
function invalid(details = []) { throw Object.assign(fail(422, 'AI_INPUT_INVALID', 'Invalid AI request'), { details }); }
function validate(body) {
  if (!body || typeof body !== 'object' || Array.isArray(body) || Object.keys(body).some(k => !['clientMessageId', 'kind', 'body'].includes(k)) || typeof body.clientMessageId !== 'string' || !body.clientMessageId.trim() || body.clientMessageId.length > 64 || body.kind !== 'TEXT') invalid();
  if (typeof body.body !== 'string' || Array.from(body.body.trim()).length < 1 || Array.from(body.body.trim()).length > 4000) invalid([{ field: 'body', reason: 'LENGTH_OUT_OF_RANGE' }]);
  return { clientMessageId: body.clientMessageId, body: body.body.trim() };
}
async function replay(db, actor, id, input) {
  const found = await db.query(`SELECT ${columns} FROM messages WHERE sender_id=$1 AND client_message_id=$2`, [actor, input.clientMessageId]);
  if (!found.rowCount) return null;
  const message = found.rows[0];
  if (message.conversation_id.toLowerCase() !== id.toLowerCase() || message.kind !== 'TEXT' || message.body !== input.body) throw fail(409, 'IDEMPOTENCY_CONFLICT', 'Client message id is already in use');
  const run = await db.query('SELECT p.* FROM ai_turns t JOIN ai_run_projections p ON p.id=t.current_run_id WHERE t.source_message_id=$1', [message.id]);
  if (!run.rowCount) throw fail(409, 'IDEMPOTENCY_CONFLICT', 'Client message id is already in use');
  return { created: false, message: { ...message, seq: String(message.seq) }, aiRun: runProjection(run.rows[0]) };
}
async function checkActive(db, id) {
  const active = await db.query("SELECT 1 FROM ai_turns WHERE conversation_id=$1 AND status IN ('QUEUED','RUNNING') LIMIT 1", [id]);
  if (active.rowCount) throw fail(409, 'AI_TURN_IN_PROGRESS', 'An AI turn is in progress');
}
async function sendAiMessage(db, { conversation, actor, role, body, correlationId, enabled, aiClient, requireParticipant, userToken, delegatedEnabled = aiDelegatedEnabled, authorizationClient = authAuthorization }) {
  const id = conversation.id, input = validate(body);
  if (!['ATTENDEE', 'ORGANIZER'].includes(role)) throw fail(403, 'AI_FEATURE_FORBIDDEN', 'AI chat is not available for this role');
  let existing = await replay(db, actor, id, input);
  if (existing) return existing;
  if (!enabled) throw fail(503, 'AI_DISABLED', 'AI chat is disabled');
  if (conversation.ai_lifecycle === 'ARCHIVED') throw fail(409, 'CONVERSATION_ARCHIVED', 'Conversation is archived');
  await checkActive(db, id);
  let quota;
  try { quota = await aiClient.checkQuota(actor); } catch (_) { throw fail(503, 'AI_DISABLED', 'AI chat is unavailable'); }
  if (!quota.allowed) throw Object.assign(fail(429, quota.code, 'AI quota exceeded'), { details: [{ field: 'quota', reason: quota.reason }], retryAfter: quota.retryAfterSeconds });
  const runId = randomUUID(), deadlineAt = new Date(Date.now() + 90000).toISOString();
  const delegated = delegatedEnabled && conversation.participant_role === 'ATTENDEE';
  let authorizationRef = null, committed = false;
  if (delegated) {
    try { ({ authorizationRef } = await authorizationClient.register({ userToken, runId, deadlineAt })); }
    catch { throw fail(503, 'AI_AUTHORIZATION_UNAVAILABLE', 'AI authorization is unavailable'); }
  }
  let client;
  try { client = await db.connect(); } catch (error) {
    if (authorizationRef) await authAuthorization.revokeRun(authorizationRef, runId, authorizationClient);
    throw error;
  }
  try {
    await client.query('BEGIN');
    await client.query('SELECT pg_advisory_xact_lock(hashtextextended($1, 0))', [`chat-sender:${actor}`]);
    await client.query('SELECT pg_advisory_xact_lock(hashtextextended($1, 0))', [`ai-conversation:${id}`]);
    await requireParticipant(client, id, actor);
    existing = await replay(client, actor, id, input);
    if (existing) { await client.query('COMMIT'); return existing; }
    const locked = await client.query('SELECT ai_lifecycle, ai_context FROM conversations WHERE id=$1 FOR UPDATE', [id]);
    if (locked.rows[0].ai_lifecycle === 'ARCHIVED') throw fail(409, 'CONVERSATION_ARCHIVED', 'Conversation is archived');
    await checkActive(client, id);
    const seq = await client.query('UPDATE conversations SET last_message_seq=last_message_seq+1, last_message_at=NOW(), last_message_preview=LEFT($2,255), updated_at=NOW() WHERE id=$1 RETURNING last_message_seq', [id, input.body]);
    const messageId = randomUUID(), turnId = randomUUID();
    const message = await client.query(`INSERT INTO messages (id,conversation_id,seq,sender_id,sender_role,client_message_id,kind,body) VALUES ($1,$2,$3,$4,$5,$6,'TEXT',$7) RETURNING ${columns}`, [messageId, id, seq.rows[0].last_message_seq, actor, role, input.clientMessageId, input.body]);
    await client.query("INSERT INTO ai_turns (id,conversation_id,source_message_id,current_run_id,status) VALUES ($1,$2,$3,$4,'QUEUED')", [turnId, id, messageId, runId]);
    const run = delegated
      ? await client.query("INSERT INTO ai_run_projections (id,turn_id,attempt,execution_status,delivery_status,version,deadline_at) VALUES ($1,$2,1,'QUEUED','PENDING',1,$3) RETURNING *", [runId, turnId, deadlineAt])
      : await client.query("INSERT INTO ai_run_projections (id,turn_id,attempt,execution_status,delivery_status,version,deadline_at) VALUES ($1,$2,1,'QUEUED','PENDING',1,NOW()+INTERVAL '90 seconds') RETURNING *", [runId, turnId]);
    const context = locked.rows[0].ai_context;
    const dispatch = { schemaVersion: 1, runId, turnId, attempt: 1, conversationId: id, sourceMessageId: messageId, requesterRef: actor, feature: 'AI_CHAT', contextRefs: context ? [context] : [], authorizationMode: delegated ? 'DELEGATED' : 'PUBLIC_RAG', authorizationRef, deadlineAt: new Date(run.rows[0].deadline_at).toISOString(), promptConfigRef: 'chat:v1', correlationId, causationId: messageId };
    await client.query("INSERT INTO ai_dispatch_outbox (id,kind,run_id,idempotency_key,body,status) VALUES ($1,'DISPATCH',$2,$3,$4::jsonb,'PENDING')", [randomUUID(), runId, `chat-run:${runId}`, JSON.stringify(dispatch)]);
    await client.query('COMMIT');
    committed = true;
    return { created: true, message: { ...message.rows[0], seq: String(message.rows[0].seq) }, aiRun: runProjection(run.rows[0]) };
  } catch (error) {
    await client.query('ROLLBACK');
    if (error.code === '23505') {
      const prior = await replay(db, actor, id, input);
      if (prior) return prior;
      if (error.constraint === 'ai_turns_one_active_per_conversation') throw fail(409, 'AI_TURN_IN_PROGRESS', 'An AI turn is in progress');
    }
    throw error;
  } finally { client.release(); if (!committed && authorizationRef) await authAuthorization.revokeRun(authorizationRef, runId, authorizationClient); }
}
module.exports = { sendAiMessage, validate };
