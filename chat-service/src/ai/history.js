const { runProjection } = require('./projection');
const { checkMessages } = require('./contentAccess');

function conversationFields(row) {
  return { type: 'AI_CHAT', context: row.ai_context ?? null, locale: row.locale,
    aiLifecycle: row.ai_lifecycle, version: row.version };
}

async function activeRun(db, conversationId) {
  const result = await db.query(`SELECT p.* FROM ai_turns t JOIN ai_run_projections p ON p.id=t.current_run_id
    WHERE t.conversation_id=$1 AND t.status IN ('QUEUED','RUNNING')`, [conversationId]);
  return result.rows.length ? runProjection(result.rows[0]) : null;
}

async function messagesWithTurns(db, conversationId, rows, checkContentAccess, emit = require('../realtime/realtime').emitToAiOwner) {
  const assistants = rows.filter(row => row.sender_role === 'AI_ASSISTANT' && row.content_status !== 'REDACTED' && row.moderation_status !== 'REDACTED');
  const hasRefs = assistants.some(row => Array.isArray(row.content_access_refs) && row.content_access_refs.length);
  const owner = hasRefs ? await db.query("SELECT ai_owner_id FROM conversations WHERE id=$1 AND type='AI_CHAT'", [conversationId]) : { rows: [] };
  const access = await checkMessages(assistants, checkContentAccess, owner.rows[0]?.ai_owner_id);
  const checkedIds = assistants.filter(row => row.content_access_refs != null).map(row => row.id);
  if (checkedIds.length) {
    const current = await db.query('SELECT id, content_status FROM messages WHERE conversation_id=$1 AND id=ANY($2::uuid[])', [conversationId, checkedIds]);
    for (const row of current.rows) if (row.content_status === 'REDACTED') access.set(row.id, 'REDACTED');
  }
  const revoked = assistants.filter(row => access.get(row.id) === 'REDACTED');
  if (revoked.length) {
    const client = await db.connect();
    let changed = [];
    try {
      await client.query('BEGIN');
      const result = await client.query(`UPDATE messages SET content_status='REDACTED' WHERE conversation_id=$1 AND id=ANY($2::uuid[]) AND content_status IS DISTINCT FROM 'REDACTED' RETURNING id, seq`, [conversationId, revoked.map(row => row.id)]);
      changed = result.rows;
      await client.query(`UPDATE conversations SET last_message_preview=NULL WHERE id=$1 AND last_message_seq=ANY($2::bigint[])`, [conversationId, revoked.map(row => row.seq)]);
      await client.query('COMMIT');
    } catch (error) { await client.query('ROLLBACK'); throw error; } finally { client.release(); }
    for (const row of changed) Promise.resolve().then(() => emit(conversationId, 'message:redacted', { conversationId, messageId: row.id, contentStatus: 'REDACTED' })).catch(() => {});
  }
  const ids = rows.filter(row => row.sender_role !== 'AI_ASSISTANT').map(row => row.id);
  const turns = ids.length ? await db.query(`SELECT t.id AS ai_turn_id, t.source_message_id, t.accepted_message_id, p.*
    FROM ai_turns t JOIN ai_run_projections p ON p.id=t.current_run_id
    WHERE t.conversation_id=$1 AND t.source_message_id=ANY($2::uuid[])`, [conversationId, ids]) : { rows: [] };
  const byMessage = new Map(turns.rows.map(row => [row.source_message_id, row]));
  return rows.map(row => {
    const { content_status: contentStatus, content_access_refs, ...message } = row;
    message.seq = String(message.seq);
    if (message.sender_role === 'AI_ASSISTANT') {
      const redacted = contentStatus === 'REDACTED' || message.moderation_status === 'REDACTED' || access.get(row.id) === 'REDACTED' || access.get(row.id) === 'UNVERIFIED';
      return { ...message, body: redacted ? null : message.body, payload: redacted ? null : message.payload,
        contentStatus: redacted ? 'REDACTED' : 'AVAILABLE' };
    }
    const turn = byMessage.get(message.id);
    if (!turn) throw new Error('AI message has no current turn projection');
    return { ...message, aiTurn: { id: turn.ai_turn_id, currentRun: runProjection(turn),
      acceptedMessageId: turn.accepted_message_id ?? null } };
  });
}

module.exports = { conversationFields, activeRun, messagesWithTurns };
