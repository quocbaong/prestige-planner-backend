const { fail } = require('./errors');
const { checkMessages } = require('./contentAccess');

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
function validate(body) {
  if (!body || typeof body !== 'object' || Array.isArray(body) ||
      Object.keys(body).length !== 4 || Object.keys(body).some(k => !['runId', 'sourceMessageId', 'maxMessages', 'maxInputTokens'].includes(k)) ||
      typeof body.runId !== 'string' || !uuid.test(body.runId) || typeof body.sourceMessageId !== 'string' || !uuid.test(body.sourceMessageId) ||
      !Number.isSafeInteger(body.maxMessages) || body.maxMessages < 1 || body.maxMessages > 20 ||
      !Number.isSafeInteger(body.maxInputTokens) || body.maxInputTokens < 1) {
    throw fail(422, 'AI_INPUT_INVALID', 'Invalid AI request');
  }
}

async function binding(database, body) {
  const result = await database.query(`SELECT p.execution_status, p.deadline_at, t.status AS turn_status,
    t.current_run_id, t.source_message_id, c.id AS conversation_id, c.type, c.ai_owner_id, c.ai_context,
    o.body AS dispatch_body, EXISTS (SELECT 1 FROM conversation_participants cp WHERE cp.conversation_id=c.id
      AND cp.user_id=c.ai_owner_id AND cp.left_at IS NULL) AS active_participant
    FROM ai_run_projections p JOIN ai_turns t ON t.id=p.turn_id JOIN conversations c ON c.id=t.conversation_id
    LEFT JOIN ai_dispatch_outbox o ON o.run_id=p.id AND o.kind='DISPATCH' WHERE p.id=$1`, [body.runId]);
  if (!result.rowCount) throw fail(404, 'AI_RUN_NOT_FOUND', 'Run not found');
  const row = result.rows[0];
  if (row.current_run_id !== body.runId.toLowerCase() || row.source_message_id !== body.sourceMessageId.toLowerCase() ||
      !['QUEUED', 'RUNNING'].includes(row.execution_status) || !['QUEUED', 'RUNNING'].includes(row.turn_status) ||
      !(new Date(row.deadline_at).getTime() > Date.now())) throw fail(409, 'AI_RUN_CONFLICT', 'Run is not active');
  if (row.type !== 'AI_CHAT' || !row.active_participant || !['PUBLIC_RAG', 'DELEGATED'].includes(row.dispatch_body?.authorizationMode) ||
      !Array.isArray(row.dispatch_body.contextRefs)) {
    throw fail(403, 'FORBIDDEN', 'Context access denied');
  }
  return row;
}

async function getContext(database, checkAccess, body, checkContentAccess, grant, authorizationClient) {
  validate(body);
  const first = await binding(database, body);
  let delegatedVersion;
  if (first.dispatch_body.authorizationMode === 'DELEGATED') {
    try {
      if (typeof grant !== 'string' || !grant || typeof first.dispatch_body.authorizationRef !== 'string' || !first.dispatch_body.authorizationRef) throw new Error();
      const claims = await require('../middleware/auth').verifySignedToken(grant);
      if (claims.typ !== 'delegated_access' || claims.aud !== 'chat-service' || claims.act !== 'ai-service' ||
          !Array.isArray(claims.scopes) || !claims.scopes.includes('chat:context:read') || claims.sub !== first.ai_owner_id ||
          claims.run_id !== body.runId || claims.authorization_ref !== first.dispatch_body.authorizationRef) throw new Error();
      const decision = await (authorizationClient || require('../integration/authAuthorizationClient')).introspect(first.dispatch_body.authorizationRef);
      if (decision.active !== true || decision.subjectRef !== first.ai_owner_id || !Number.isSafeInteger(decision.accessVersion)) throw new Error();
      delegatedVersion = `delegated:${decision.accessVersion}`;
      const updated = await database.query('UPDATE ai_run_projections SET access_version=$2 WHERE id=$1 AND (access_version IS NULL OR access_version=$2) RETURNING access_version', [body.runId, delegatedVersion]);
      if (!updated.rowCount) throw new Error();
    } catch { throw fail(403, 'FORBIDDEN', 'Context access denied'); }
  }
  let access;
  try { access = await checkAccess(first.ai_owner_id); } catch { /* fail closed */ }
  if (!access || access.allowed !== true || typeof access.checkedAt !== 'string' || !access.checkedAt) {
    throw fail(403, 'FORBIDDEN', 'Context access denied');
  }
  const row = await binding(database, body);
  if (row.ai_owner_id !== first.ai_owner_id || row.dispatch_body.authorizationMode !== first.dispatch_body.authorizationMode ||
      (delegatedVersion && row.dispatch_body.authorizationRef !== first.dispatch_body.authorizationRef)) throw fail(403, 'FORBIDDEN', 'Context access denied');
  const result = await database.query(`SELECT m.id, m.seq, m.sender_id, m.sender_role, m.body, m.accepted_answer_turn_id, m.content_access_refs
    FROM messages m JOIN messages source ON source.id=$2 AND source.conversation_id=m.conversation_id
    WHERE m.conversation_id=$1 AND m.seq<=source.seq AND m.kind='TEXT' AND m.body IS NOT NULL AND m.body<>''
      AND (m.content_status IS NULL OR m.content_status<>'REDACTED')
      AND ((m.sender_id=$3 AND m.sender_role IN ('ATTENDEE','ORGANIZER')
          -- Only the question being asked plus questions that got an answer: a failed or cancelled ask
          -- left in the history reads as still open, and the model answers it again on every later turn.
          AND (m.id=$2 OR EXISTS (SELECT 1 FROM ai_turns t WHERE t.source_message_id=m.id AND t.accepted_message_id IS NOT NULL)))
        OR (m.sender_role='AI_ASSISTANT' AND m.accepted_answer_turn_id IS NOT NULL))
    ORDER BY m.seq DESC LIMIT $4`, [row.conversation_id, body.sourceMessageId, row.ai_owner_id, body.maxMessages]);
  const sourceAccess = await checkMessages(result.rows.filter(m => m.sender_role === 'AI_ASSISTANT'), checkContentAccess, row.ai_owner_id);
  let budget = Math.min(body.maxInputTokens, 12000);
  const messages = [];
  for (const message of result.rows) {
    if (message.sender_role === 'AI_ASSISTANT' && sourceAccess.get(message.id) !== 'AVAILABLE') continue;
    const cost = Buffer.byteLength(message.body, 'utf8') + 8;
    if (cost > budget) break;
    budget -= cost;
    messages.push({ id: message.id, role: message.sender_role === 'AI_ASSISTANT' ? 'assistant' : 'user', body: message.body });
  }
  return { conversationId: row.conversation_id, contextRevision: body.sourceMessageId,
    messages: messages.reverse(), contextRefs: row.dispatch_body.contextRefs, accessVersion: delegatedVersion || `public_rag:${access.checkedAt}` };
}
module.exports = { getContext };
