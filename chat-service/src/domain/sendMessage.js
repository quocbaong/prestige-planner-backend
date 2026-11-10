const { randomUUID } = require('node:crypto');
const { filterContact } = require('./contactFilter');
const { requireParticipant, fail } = require('../routes/conversationRoutes');

const publicColumns = `id, conversation_id, seq, sender_id, sender_role, client_message_id,
  kind, body, payload, moderation_status, created_at`;

async function sendMessageInTransaction(client, { conversationId, actor, clientMessageId, body, kind = 'TEXT', payload = null, shouldMask, correlationId }) {
    await client.query('SELECT pg_advisory_xact_lock(hashtextextended($1, 0))', [`chat-sender:${actor}`]);
    const conversation = await requireParticipant(client, conversationId, actor);
    const blocked = await client.query(`SELECT 1 FROM user_blocks b
      JOIN conversation_participants p ON p.conversation_id = $1 AND p.left_at IS NULL AND p.user_id <> $2
      WHERE (b.blocker_id = $2 AND b.blocked_id = p.user_id)
         OR (b.blocker_id = p.user_id AND b.blocked_id = $2)
      LIMIT 1`, [conversationId, actor]);
    if (blocked.rowCount) throw fail(403, 'USER_BLOCKED', 'Cannot send message because a block is active between participants');
    const previous = await client.query(`SELECT ${publicColumns} FROM messages WHERE sender_id=$1 AND client_message_id=$2`, [actor, clientMessageId]);
    if (previous.rowCount) {
      const existingMsg = previous.rows[0];
      if (
        existingMsg.conversation_id !== conversationId ||
        existingMsg.kind !== kind ||
        (kind === 'ATTACHMENT' && existingMsg.payload?.attachmentId !== payload?.attachmentId)
      ) {
        throw fail(409, 'IDEMPOTENCY_CONFLICT', 'Client message id is already in use');
      }
      return { created: false, message: existingMsg };
    }
    const locked = await client.query('SELECT stage, context_type, event_reply_after_seq FROM conversations WHERE id=$1 FOR UPDATE', [conversationId]);
    if (locked.rows[0].stage === 'ARCHIVED') throw fail(409, 'CONVERSATION_ARCHIVED', 'Conversation is archived');
    if (locked.rows[0].stage === 'CLOSED') {
      if (conversation.context_type === 'EVENT' && conversation.participant_role !== 'ATTENDEE') {
        throw fail(409, 'CONVERSATION_CLOSED', 'Conversation is closed');
      }
      const reopened = await client.query(`UPDATE conversations SET stage=COALESCE(previous_stage,'INQUIRY'),
        event_reply_after_seq=CASE WHEN context_type='EVENT' THEN last_message_seq ELSE event_reply_after_seq END,
        closed_at=NULL, updated_at=NOW() WHERE id=$1 AND closed_at IS NOT NULL
        AND (context_type='EVENT' OR previous_stage IN ('INQUIRY','NEGOTIATION'))
        AND closed_at > NOW() - INTERVAL '30 days' RETURNING event_reply_after_seq`, [conversationId]);
      if (!reopened.rowCount) throw fail(409, 'CONVERSATION_CLOSED', 'Conversation cannot be reopened');
      locked.rows[0].event_reply_after_seq = reopened.rows[0].event_reply_after_seq;
    }
    if (conversation.context_type === 'EVENT' && conversation.participant_role === 'ORGANIZER') {
      const inquiry = await client.query(`SELECT 1 FROM messages WHERE conversation_id=$1 AND sender_role='ATTENDEE'
        AND seq>$2 LIMIT 1`, [conversationId, locked.rows[0].event_reply_after_seq]);
      if (!inquiry.rowCount) throw fail(403, 'ATTENDEE_MESSAGE_REQUIRED', 'Attendee must send a message first');
    }
    if (conversation.context_type === 'EVENT' && conversation.participant_role === 'ATTENDEE') {
      const current = await client.query(`SELECT participant_badge FROM conversation_participants
        WHERE conversation_id=$1 AND user_id=$2 AND left_at IS NULL`, [conversationId, actor]);
      if (current.rows[0]?.participant_badge === 'PRE_SALE') {
      const unanswered = await client.query(`SELECT count(*)::int AS count FROM messages
        WHERE conversation_id=$1 AND sender_role='ATTENDEE' AND seq > COALESCE(
          (SELECT max(seq) FROM messages WHERE conversation_id=$1 AND sender_role='ORGANIZER'), 0)`, [conversationId]);
      if (unanswered.rows[0].count >= 3) throw fail(429, 'PRE_SALE_MESSAGE_LIMIT', 'Too many unanswered messages');
      }
    }
    const rawBody = typeof body === 'string' ? body : '';
    const filtered = shouldMask && rawBody ? filterContact(rawBody) : { body: rawBody, masked: false };
    const previewText = filtered.body && filtered.body.trim()
      ? filtered.body
      : kind === 'ATTACHMENT'
        ? `[Tệp đính kèm: ${payload?.fileName || 'File'}]`
        : filtered.body;
    const seq = await client.query(`UPDATE conversations SET last_message_seq = last_message_seq + 1,
      last_message_at = NOW(), last_message_preview = LEFT($2, 255), updated_at = NOW(),
      stage = CASE WHEN $3::boolean AND context_type = 'BOOKING' AND stage IN ('INQUIRY', 'NEGOTIATION')
        THEN 'BOOKED' ELSE stage END,
      handling_status = CASE WHEN context_type='EVENT' AND $4='ATTENDEE' THEN 'OPEN'
        WHEN context_type='EVENT' AND $4='ORGANIZER' THEN 'ANSWERED' ELSE handling_status END
      WHERE id = $1 RETURNING last_message_seq`, [conversationId, previewText, !shouldMask, conversation.participant_role]);
    const messageId = randomUUID();
    const inserted = await client.query(`INSERT INTO messages
      (id, conversation_id, seq, sender_id, sender_role, client_message_id, kind, body, payload, original_body, moderation_status)
      VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9::jsonb, $10, $11) RETURNING ${publicColumns}`,
    [messageId, conversationId, seq.rows[0].last_message_seq, actor, conversation.participant_role,
      clientMessageId, kind, filtered.body || null, payload ? JSON.stringify(payload) : null,
      filtered.masked ? rawBody : null, filtered.masked ? 'MASKED' : 'CLEAN']);
    const eventId = randomUUID();
    const envelope = { eventId, eventType: 'MessageReceived', eventVersion: 'v1', source: 'chat-service',
      payload: { conversationId, messageId, seq: String(seq.rows[0].last_message_seq), senderId: actor,
        kind, body: filterContact(previewText).body, createdAt: inserted.rows[0].created_at } };
    await client.query(`INSERT INTO outbox_events (id,aggregate_type,aggregate_id,event_type,payload)
      VALUES ($1,'CONVERSATION',$2,'MessageReceived',$3::jsonb)`, [eventId, conversationId, JSON.stringify(envelope)]);
    if (conversation.sla_tracking_eligible && ['SERVICE', 'BOOKING', 'RFP'].includes(conversation.context_type)) {
      if (conversation.participant_role === 'ORGANIZER') {
        await client.query(`INSERT INTO vendor_sla_trackers
          (conversation_id, vendor_id, organizer_id, first_inquiry_at, deadline_at)
          VALUES ($1, $2, $3, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '24 hours')
          ON CONFLICT (conversation_id) DO NOTHING`, [conversationId, conversation.vendor_id, conversation.organizer_id]);
      } else if (conversation.participant_role === 'VENDOR') {
        const response = await client.query(`UPDATE vendor_sla_trackers SET first_response_at = CURRENT_TIMESTAMP,
          response_seconds = EXTRACT(EPOCH FROM (CURRENT_TIMESTAMP - first_inquiry_at))::integer,
          status = CASE WHEN CURRENT_TIMESTAMP <= deadline_at THEN 'WITHIN_SLA' ELSE 'RESPONDED_LATE' END
          WHERE conversation_id = $1 AND status IN ('PENDING', 'EXPIRED_UNANSWERED') RETURNING vendor_id`, [conversationId]);
        if (response.rowCount) await require('./vendorSla').recordMetrics(client, response.rows[0].vendor_id);
      }
    }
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
