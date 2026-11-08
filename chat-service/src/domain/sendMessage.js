const { randomUUID } = require('node:crypto');
const { filterContact } = require('./contactFilter');
const { requireParticipant, fail } = require('../routes/conversationRoutes');

const publicColumns = `id, conversation_id, seq, sender_id, sender_role, client_message_id,
  kind, body, payload, moderation_status, created_at`;

async function sendMessageInTransaction(client, { conversationId, actor, clientMessageId, body, shouldMask, correlationId }) {
    await client.query('SELECT pg_advisory_xact_lock(hashtextextended($1, 0))', [`chat-sender:${actor}`]);
    const conversation = await requireParticipant(client, conversationId, actor);
    const previous = await client.query(`SELECT ${publicColumns} FROM messages WHERE sender_id=$1 AND client_message_id=$2`, [actor, clientMessageId]);
    if (previous.rowCount) {
      if (previous.rows[0].conversation_id !== conversationId) throw fail(409, 'IDEMPOTENCY_CONFLICT', 'Client message id is already in use');
      return { created: false, message: previous.rows[0] };
    }
    const locked = await client.query('SELECT stage FROM conversations WHERE id=$1 FOR UPDATE', [conversationId]);
    if (locked.rows[0].stage === 'ARCHIVED') throw fail(409, 'CONVERSATION_ARCHIVED', 'Conversation is archived');
    if (locked.rows[0].stage === 'CLOSED') throw fail(409, 'CONVERSATION_CLOSED', 'Conversation is closed');
    const filtered = shouldMask ? filterContact(body) : { body, masked: false };
    const seq = await client.query(`UPDATE conversations SET last_message_seq = last_message_seq + 1,
      last_message_at = NOW(), last_message_preview = LEFT($2, 255), updated_at = NOW(),
      stage = CASE WHEN $3::boolean AND context_type = 'BOOKING' AND stage IN ('INQUIRY', 'NEGOTIATION')
        THEN 'BOOKED' ELSE stage END
      WHERE id = $1 RETURNING last_message_seq`, [conversationId, filtered.body, !shouldMask]);
    const messageId = randomUUID();
    const inserted = await client.query(`INSERT INTO messages
      (id, conversation_id, seq, sender_id, sender_role, client_message_id, kind, body, original_body, moderation_status)
      VALUES ($1, $2, $3, $4, $5, $6, 'TEXT', $7, $8, $9) RETURNING ${publicColumns}`,
    [messageId, conversationId, seq.rows[0].last_message_seq, actor, conversation.participant_role,
      clientMessageId, filtered.body, filtered.masked ? body : null, filtered.masked ? 'MASKED' : 'CLEAN']);
    if (filtered.masked) {
      const count = await client.query(`SELECT count(*)::int AS count FROM messages WHERE sender_id=$1
        AND moderation_status='MASKED' AND created_at >= NOW() - INTERVAL '24 hours'`, [actor]);
      if (count.rows[0].count >= 3) {
        await client.query('UPDATE messages SET is_flagged = true WHERE id = $1', [messageId]);
        await client.query(`INSERT INTO message_reports (id, conversation_id, message_id, source, reason)
          VALUES ($1, $2, $3, 'AUTO_MODERATION', 'Repeated contact information violations')`, [randomUUID(), conversationId, messageId]);
        await client.query(`INSERT INTO chat_audit_logs (id, actor_id, actor_role, action, target_type, target_id, metadata, correlation_id)
          VALUES ($1, $2, $3, 'AUTO_MODERATION_FLAG', 'MESSAGE', $4, $5, $6)`,
        [randomUUID(), actor, conversation.participant_role, messageId, JSON.stringify({ violationCount24h: count.rows[0].count }), correlationId]);
      }
    }
    return { created: true, message: inserted.rows[0], ...(filtered.masked ? { warningCode: 'CONTACT_INFO_MASKED' } : {}) };
}

async function sendMessage(database, input) {
  const client = await database.connect();
  try {
    await client.query('BEGIN');
    const result = await sendMessageInTransaction(client, input);
    await client.query('COMMIT');
    return result;
  } catch (error) {
    await client.query('ROLLBACK');
    throw error;
  } finally {
    client.release();
  }
}

module.exports = { sendMessage, sendMessageInTransaction };
