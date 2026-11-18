const { runProjection } = require('./projection');

function conversationFields(row) {
  return { type: 'AI_CHAT', context: row.ai_context ?? null, locale: row.locale,
    aiLifecycle: row.ai_lifecycle, version: row.version };
}

async function activeRun(db, conversationId) {
  const result = await db.query(`SELECT p.* FROM ai_turns t JOIN ai_run_projections p ON p.id=t.current_run_id
    WHERE t.conversation_id=$1 AND t.status IN ('QUEUED','RUNNING')`, [conversationId]);
  return result.rows.length ? runProjection(result.rows[0]) : null;
}

async function messagesWithTurns(db, conversationId, rows) {
  const ids = rows.filter(row => row.sender_role !== 'AI_ASSISTANT').map(row => row.id);
  const turns = ids.length ? await db.query(`SELECT t.id AS ai_turn_id, t.source_message_id, t.accepted_message_id, p.*
    FROM ai_turns t JOIN ai_run_projections p ON p.id=t.current_run_id
    WHERE t.conversation_id=$1 AND t.source_message_id=ANY($2::uuid[])`, [conversationId, ids]) : { rows: [] };
  const byMessage = new Map(turns.rows.map(row => [row.source_message_id, row]));
  return rows.map(row => {
    const { content_status: contentStatus, ...message } = row;
    message.seq = String(message.seq);
    if (message.sender_role === 'AI_ASSISTANT') {
      const redacted = contentStatus === 'REDACTED' || message.moderation_status === 'REDACTED';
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
