const { randomUUID } = require('node:crypto');
const { fail } = require('./errors');
const { validateKey, hashBody } = require('./idempotency');
const { runProjection, aiStatusEvent } = require('./projection');
const { checkMessages } = require('./contentAccess');

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const terminal = new Set(['SUCCEEDED', 'FAILED', 'CANCELLED', 'EXPIRED']);
const object = x => x && typeof x === 'object' && !Array.isArray(x);
const str = (x, max = 512) => typeof x === 'string' && x.length > 0 && Array.from(x).length <= max;
const date = x => str(x, 64) && /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?(?:Z|[+-]\d\d:\d\d)$/.test(x) && Number.isFinite(Date.parse(x));
const integer = x => Number.isSafeInteger(x) && x >= 1;
const fields = (x, required, optional = []) => object(x) && required.every(k => Object.hasOwn(x, k)) && Object.keys(x).every(k => [...required, ...optional].includes(k));
function validCitation(x) {
  return fields(x, ['id', 'documentId', 'documentVersion', 'chunkId', 'title', 'sourceType'], ['excerpt', 'availability']) &&
    [x.id, x.documentId, x.chunkId].every(v => typeof v === 'string' && uuid.test(v)) && integer(x.documentVersion) &&
    typeof x.title === 'string' && x.title.length <= 512 && typeof x.sourceType === 'string' && x.sourceType.length <= 512 &&
    (x.excerpt === undefined || typeof x.excerpt === 'string' && Array.from(x.excerpt).length <= 500) &&
    (x.availability === undefined || ['AVAILABLE', 'WITHDRAWN', 'FORBIDDEN'].includes(x.availability));
}
function validCard(x) {
  const routes = { EVENT_DETAILS: ['EVENT', 'eventId'], ORDER_DETAILS: ['ORDER', 'registrationId'], MY_TICKETS: ['TICKET', 'registrationId', 'ticketId'] };
  const route = routes[x?.routeKey];
  return fields(x, ['type', 'resourceId', 'title', 'status', 'asOf', 'routeKey', 'routeParams']) &&
    route && x.type === route[0] && ['resourceId', 'status', 'routeKey'].every(k => typeof x[k] === 'string' && x[k].length <= 512) &&
    typeof x.title === 'string' && Array.from(x.title).length <= 255 && date(x.asOf) && object(x.routeParams) &&
    fields(x.routeParams, route.slice(1)) && Object.values(x.routeParams).every(v => typeof v === 'string' && /^[A-Za-z0-9-]{1,64}$/.test(v));
}
function validRef(x) {
  const keys = ['owner', 'resourceType', 'resourceId', 'revision', 'accessScope'];
  return fields(x, keys) && keys.every(k => str(x[k]));
}
function validate(kind, body, key) {
  validateKey(key);
  const common = ['schemaVersion', 'eventId', 'runId', 'turnId', 'attempt', 'correlationId'];
  const required = kind === 'progress' ? [...common, 'executionStatus', 'executionVersion', 'occurredAt'] :
    [...common, 'sourceMessageId', 'status', 'completedAt', 'version', 'causationId'];
  const optional = kind === 'progress' ? [] : ['outcome', 'answer', 'citations', 'cards', 'contentAccessRefs', 'errorCode', 'retryable'];
  let valid = fields(body, required, optional) && body.schemaVersion === 1 &&
    [body.eventId, body.runId, body.turnId].every(v => typeof v === 'string' && uuid.test(v)) &&
    key === body.eventId && integer(body.attempt) && str(body.correlationId);
  if (valid && kind === 'progress') valid = body.executionStatus === 'RUNNING' && integer(body.executionVersion) && date(body.occurredAt);
  if (valid && kind === 'results') {
    valid = typeof body.sourceMessageId === 'string' && uuid.test(body.sourceMessageId) && date(body.completedAt) && integer(body.version) && str(body.causationId) &&
      ['SUCCEEDED', 'FAILED', 'CANCELLED', 'EXPIRED'].includes(body.status);
    if (valid && body.status === 'SUCCEEDED') valid = ['ANSWERED', 'NEEDS_CLARIFICATION', 'INSUFFICIENT_EVIDENCE', 'BLOCKED'].includes(body.outcome) &&
      str(body.answer, 16000) && Array.isArray(body.citations) && body.citations.length <= 6 && body.citations.every(validCitation) &&
      Array.isArray(body.cards) && body.cards.length <= 10 && body.cards.every(validCard) && Array.isArray(body.contentAccessRefs) &&
      body.contentAccessRefs.length <= 100 && body.contentAccessRefs.every(validRef) && !('errorCode' in body) && !('retryable' in body);
    else if (valid) valid = str(body.errorCode, 64) && typeof body.retryable === 'boolean' &&
      !['outcome', 'answer', 'citations', 'cards', 'contentAccessRefs'].some(k => k in body) &&
      (body.status !== 'CANCELLED' || body.errorCode === 'AI_CANCELLED' && !body.retryable) &&
      (body.status !== 'EXPIRED' || body.errorCode === 'AI_TIMEOUT') && (body.status !== 'FAILED' || body.errorCode !== 'AI_CANCELLED');
  }
  if (!valid) throw fail(422, 'AI_INPUT_INVALID', 'Invalid AI request');
}
function event(row) {
  return aiStatusEvent(row.conversation_id, runProjection(row));
}
async function handleEvent({ database, checkAccess, checkContentAccess, authorizationClient, emit = require('../realtime/realtime').emitToAiOwner }, kind, body, key) {
  validate(kind, body, key);
  const client = await database.connect(), hash = hashBody(body);
  let response, changed, message, row;
  try {
    let access, accessOwner, sourceAccess, delegatedAccess, binding;
    if (kind === 'results' && body.status === 'SUCCEEDED') {
      const owner = await client.query(`SELECT c.ai_owner_id, o.body AS dispatch_body FROM ai_run_projections p
        JOIN ai_turns t ON t.id=p.turn_id JOIN conversations c ON c.id=t.conversation_id LEFT JOIN ai_dispatch_outbox o ON o.run_id=p.id AND o.kind='DISPATCH' WHERE p.id=$1`, [body.runId]);
      accessOwner = owner.rows[0]?.ai_owner_id;
      binding = owner.rows[0]?.dispatch_body;
      if (binding?.authorizationMode === 'DELEGATED') {
        try { delegatedAccess = await (authorizationClient || require('../integration/authAuthorizationClient')).introspect(binding.authorizationRef); } catch { /* fail closed */ }
      }
      if (body.contentAccessRefs.length) sourceAccess = (await checkMessages([{ id: 'result', content_access_refs: body.contentAccessRefs }], checkContentAccess, accessOwner)).get('result');
      if (accessOwner) {
        try { access = await checkAccess(accessOwner); } catch { /* fail closed */ }
      }
    }
    await client.query('BEGIN');
    await client.query('SELECT pg_advisory_xact_lock(hashtextextended($1, 0))', [body.eventId.toLowerCase()]);
    const prior = await client.query('SELECT kind, request_hash, response FROM ai_inbound_events WHERE event_id=$1', [body.eventId]);
    if (prior.rowCount) {
      if (prior.rows[0].kind !== kind.toUpperCase() || prior.rows[0].request_hash !== hash) throw fail(409, 'IDEMPOTENCY_CONFLICT', 'Idempotency key already used with a different request');
      response = prior.rows[0].response;
    } else {
      const found = await client.query(`SELECT p.*, t.conversation_id, t.source_message_id, t.current_run_id, t.accepted_message_id,
        c.ai_owner_id, (SELECT body->>'authorizationRef' FROM ai_dispatch_outbox WHERE run_id=p.id AND kind='DISPATCH' LIMIT 1) AS authorization_ref, (SELECT body->>'authorizationMode' FROM ai_dispatch_outbox WHERE run_id=p.id AND kind='DISPATCH' LIMIT 1) AS authorization_mode FROM ai_run_projections p JOIN ai_turns t ON t.id=p.turn_id
        JOIN conversations c ON c.id=t.conversation_id WHERE p.id=$1 FOR UPDATE OF t,p`, [body.runId]);
      if (!found.rowCount) throw fail(404, 'AI_RUN_NOT_FOUND', 'Run not found');
      row = found.rows[0];
      if (row.turn_id !== body.turnId.toLowerCase() || row.attempt !== body.attempt ||
          (kind === 'results' && row.source_message_id !== body.sourceMessageId.toLowerCase())) throw fail(409, 'AI_RUN_CONFLICT', 'Run binding mismatch');
      const old = row.current_run_id !== row.id;
      if (kind === 'progress') {
        const reason = old ? 'AI_RUN_SUPERSEDED' : terminal.has(row.execution_status) ? 'AI_RUN_TERMINAL' :
          body.executionVersion <= (row.executed_version || 0) ? 'AI_PROGRESS_STALE' : null;
        if (reason) response = { accepted: false, projectionVersion: row.version, reasonCode: reason };
        else {
          const updated = await client.query("UPDATE ai_run_projections SET execution_status='RUNNING', executed_version=$2, version=version+1, updated_at=NOW() WHERE id=$1 RETURNING *", [row.id, body.executionVersion]);
          await client.query("UPDATE ai_turns SET status='RUNNING', version=version+1, updated_at=NOW() WHERE id=$1", [row.turn_id]);
          row = { ...row, ...updated.rows[0] }; changed = true;
          response = { accepted: true, projectionVersion: row.version };
        }
      } else {
        let reason = old ? 'AI_RUN_SUPERSEDED' : terminal.has(row.execution_status) ? 'AI_RUN_TERMINAL' : null;
        let expired = !reason && Date.now() > new Date(row.deadline_at).getTime();
        if (expired) reason = 'AI_TIMEOUT';
        if (!reason && body.status === 'SUCCEEDED') {
          const participant = await client.query('SELECT 1 FROM conversation_participants WHERE conversation_id=$1 AND user_id=$2 AND left_at IS NULL FOR SHARE', [row.conversation_id, row.ai_owner_id]);
          if (sourceAccess && sourceAccess !== 'AVAILABLE' || row.ai_owner_id !== accessOwner || !participant.rowCount || !access || access.allowed !== true || !str(access.checkedAt)) reason = 'AI_CONTEXT_REVOKED';
          if ((row.authorization_mode === 'DELEGATED' || binding?.authorizationMode === 'DELEGATED') && (row.authorization_mode !== 'DELEGATED' || binding?.authorizationMode !== 'DELEGATED' || binding.authorizationRef !== row.authorization_ref || delegatedAccess?.active !== true || delegatedAccess.subjectRef !== row.ai_owner_id || !Number.isSafeInteger(delegatedAccess.accessVersion) || row.access_version !== `delegated:${delegatedAccess.accessVersion}`)) reason = 'AI_CONTEXT_REVOKED';
        }
        if (!reason && Date.now() > new Date(row.deadline_at).getTime()) { expired = true; reason = 'AI_TIMEOUT'; }
        if (!reason && body.status === 'SUCCEEDED') {
          const seq = await client.query('UPDATE conversations SET last_message_seq=last_message_seq+1, last_message_at=NOW(), last_message_preview=LEFT($2,255), updated_at=NOW() WHERE id=$1 RETURNING last_message_seq', [row.conversation_id, body.answer]);
          const payload = { schemaVersion: 1, turnId: row.turn_id, runId: row.id, outcome: body.outcome, citations: body.citations, cards: body.cards };
          const messageId = randomUUID();
          const inserted = await client.query(`INSERT INTO messages (id,conversation_id,seq,sender_id,sender_role,client_message_id,kind,body,payload,content_access_refs,accepted_answer_turn_id)
            VALUES ($1,$2,$3,'AI_ASSISTANT','AI_ASSISTANT',$8,'TEXT',$4,$5::jsonb,$6::jsonb,$7)
            ON CONFLICT (accepted_answer_turn_id) DO NOTHING RETURNING id,conversation_id,seq,sender_id,sender_role,client_message_id,kind,body,payload,moderation_status,created_at`,
          [messageId, row.conversation_id, seq.rows[0].last_message_seq, body.answer, JSON.stringify(payload), JSON.stringify(body.contentAccessRefs), row.turn_id, messageId]);
          if (inserted.rowCount) message = { ...inserted.rows[0], seq: String(inserted.rows[0].seq) };
          else {
            const existing = await client.query('SELECT id FROM messages WHERE accepted_answer_turn_id=$1', [row.turn_id]);
            message = { id: existing.rows[0].id }; 
          }
          response = { accepted: true, messageId: message.id, deliveryStatus: 'COMMITTED' };
        } else response = { accepted: false, deliveryStatus: reason ? 'SUPPRESSED' : body.status === 'CANCELLED' ? 'SUPPRESSED' : 'FAILED', ...(reason ? { reasonCode: reason } : {}) };
        if (!old && !terminal.has(row.execution_status)) {
          const status = expired ? 'EXPIRED' : reason ? 'FAILED' : body.status;
          const delivery = response.deliveryStatus;
          const errorCode = expired ? 'AI_TIMEOUT' : reason || body.errorCode || null;
          const retryable = expired ? true : reason ? false : body.retryable ?? null;
          const updated = await client.query('UPDATE ai_run_projections SET execution_status=$2, delivery_status=$3, error_code=$4, retryable=$5, message_id=$6, executed_version=$7, version=version+1, updated_at=NOW() WHERE id=$1 RETURNING *', [row.id, status, delivery, errorCode, retryable, response.messageId || null, body.version]);
          await client.query('UPDATE ai_turns SET status=$2, accepted_message_id=$3, version=version+1, updated_at=NOW() WHERE id=$1', [row.turn_id, status, response.messageId || null]);
          row = { ...row, ...updated.rows[0] }; changed = true;
        }
        const ack = { resultEventId: body.eventId, ...(response.messageId ? { messageId: response.messageId } : {}), deliveryStatus: response.deliveryStatus === 'COMMITTED' ? 'COMMITTED' : 'SUPPRESSED' };
        await client.query("INSERT INTO ai_dispatch_outbox (id,kind,run_id,idempotency_key,body,status) VALUES ($1,'ACK',$2,$3,$4::jsonb,'PENDING')", [randomUUID(), row.id, `ack:${body.eventId}`, JSON.stringify(ack)]);
      }
      await client.query('INSERT INTO ai_inbound_events (event_id,kind,run_id,request_hash,response) VALUES ($1,$2,$3,$4,$5::jsonb)', [body.eventId, kind.toUpperCase(), body.runId, hash, JSON.stringify(response)]);
    }
    await client.query('COMMIT');
  } catch (error) { await client.query('ROLLBACK'); throw error; } finally { client.release(); }
  if (kind === 'results' && row?.authorization_ref) await require('../integration/authAuthorizationClient').revokeRun(row.authorization_ref, row.id, authorizationClient);
  if (message?.seq) Promise.resolve().then(() => emit(row.conversation_id, 'message:new', { message })).catch(() => {});
  if (changed) Promise.resolve().then(() => emit(row.conversation_id, 'ai:status', event(row))).catch(() => {});
  return response;
}
module.exports = { handleEvent, validate };
