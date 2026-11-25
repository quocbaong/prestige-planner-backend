const { randomUUID } = require('node:crypto');
const { database } = require('../config/dependencies');
const { emitConversation, emitConversationUpdated } = require('../realtime/realtime');
const { log } = require('../observability/logger');
const { fail } = require('../ai/errors');
const uuidPattern = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
function validateMessage(value) {
  if (!value || typeof value !== 'object' || Array.isArray(value) || typeof value.clientMessageId !== 'string' ||
      !value.clientMessageId.trim() || value.clientMessageId.length > 64 || value.kind !== 'TEXT' ||
      typeof value.body !== 'string' || !value.body.trim() || value.body.length > 50000) throw fail(400, 'INVALID_REQUEST', 'Invalid message');
}
function publish(id, event, payload, except) { emitConversation(id, event, payload, except).catch(error => log('error', 'realtime.emit.failed', { error: error.message })); }
function publishUpdate(id) { emitConversationUpdated(id).catch(error => log('error', 'realtime.emit.failed', { error: error.message })); }

async function createEventConversation(req, actor, eventId, topic, initialMessage, { requireEligible = false } = {}) {
  if (!uuidPattern.test(eventId || '') || !uuidPattern.test(actor) ||
      !['TICKET_INFO', 'EVENT_PROGRAM', 'REFUND_SUPPORT', 'OTHER'].includes(topic)) {
    throw fail(400, 'INVALID_REQUEST', 'Invalid event context or topic');
  }
  eventId = eventId.toLowerCase();
  if (String(req.auth.role || '').toUpperCase() !== 'ATTENDEE') throw fail(403, 'FORBIDDEN', 'Only attendees can open event conversations');
  if (initialMessage !== undefined) validateMessage(initialMessage);
  const { verifyEvent, getAttendeeStatus } = require('../integration/attendeeContextClient');
  const event = await verifyEvent(eventId, { allowUnavailable: true });
  if (event.organizerId === actor) throw fail(403, 'FORBIDDEN', 'Cannot contact yourself');
  const client = await database.connect();
  let id, created = false, firstMessage, reopened = false;
  try {
    await client.query('BEGIN');
    if (initialMessage !== undefined) await client.query('SELECT pg_advisory_xact_lock(hashtextextended($1, 0))', [`chat-sender:${actor}`]);
    await client.query('SELECT pg_advisory_xact_lock(hashtextextended($1, 0))', [`event-attendee:${actor}`]);
    const existing = await client.query(`SELECT id,stage,closed_at,organizer_id FROM conversations
      WHERE type='HUMAN_CHAT' AND context_type='EVENT' AND context_id=$1 AND initiator_id=$2 FOR UPDATE`, [eventId, actor]);
    if (existing.rowCount) {
      const conversation = existing.rows[0];
      if (conversation.organizer_id !== event.organizerId) throw fail(403, 'FORBIDDEN', 'Event organizer has changed');
      id = conversation.id;
      if ((!event.isApproved || event.status !== 'PUBLISHED') && !(conversation.stage === 'ARCHIVED' && initialMessage === undefined && !requireEligible)) {
        throw fail(403, 'EVENT_UNAVAILABLE_FOR_CHAT', 'Event is not available for chat');
      }
      if (conversation.stage === 'CLOSED') {
        const result = await client.query(`UPDATE conversations SET stage=COALESCE(previous_stage,'INQUIRY'),
          event_reply_after_seq=last_message_seq, closed_at=NULL, updated_at=NOW()
          WHERE id=$1 AND closed_at IS NOT NULL AND closed_at > NOW() - INTERVAL '30 days' RETURNING id`, [id]);
        if (!result.rowCount) throw fail(409, 'CONVERSATION_CLOSED', 'Conversation cannot be reopened');
        reopened = true;
      }
    } else {
      if (!event.isApproved || event.status !== 'PUBLISHED') throw fail(403, 'EVENT_UNAVAILABLE_FOR_CHAT', 'Event is not available for chat');
      const status = await getAttendeeStatus(eventId, actor);
      if (!status.hasConfirmedTicket) {
        const daily = await client.query(`SELECT count(*)::int AS count FROM conversations
          WHERE type='HUMAN_CHAT' AND context_type='EVENT' AND initiator_id=$1
            AND (created_at AT TIME ZONE 'Asia/Ho_Chi_Minh')::date = (NOW() AT TIME ZONE 'Asia/Ho_Chi_Minh')::date`, [actor]);
        if (daily.rows[0].count >= 5) throw fail(429, 'PRE_SALE_DAILY_LIMIT', 'Daily event conversation limit reached');
      }
      id = randomUUID();
      const pairKey = JSON.stringify(['EVENT', eventId, actor]);
      await client.query(`INSERT INTO conversations (id,context_type,context_id,stage,topic,title,initiator_id,organizer_id,event_id,pair_key)
        VALUES ($1,'EVENT',$2,'INQUIRY',$3,$4,$5,$6,$2,$7)`, [id, eventId, topic, event.title || null, actor, event.organizerId, pairKey]);
      await client.query(`INSERT INTO conversation_participants (conversation_id,user_id,role,display_name,participant_badge,registration_code)
        VALUES ($1,$2,'ATTENDEE',$3,$4,$6),($1,$5,'ORGANIZER','Organizer',NULL,NULL)`,
      [id, actor, String(req.auth.fullName || 'Attendee').slice(0,120), status.hasConfirmedTicket ? 'TICKET_HOLDER' : 'PRE_SALE', event.organizerId, status.registrationCode]);
      created = true;
    }
    if (initialMessage !== undefined) {
      const { sendMessageInTransaction } = require('../domain/sendMessage');
      firstMessage = await sendMessageInTransaction(client, { conversationId: id, actor,
        clientMessageId: initialMessage.clientMessageId, body: initialMessage.body, shouldMask: true, correlationId: req.correlationId });
    }
    await client.query('COMMIT');
  } catch (error) {
    await client.query('ROLLBACK');
    throw error;
  } finally { client.release(); }
  if (created || reopened || firstMessage?.created) publishUpdate(id);
  if (firstMessage?.created) {
    publish(id, 'message:new', { message: firstMessage.message }, actor);
    if (firstMessage.autoAwayMessage) {
      publish(id, 'message:new', { message: firstMessage.autoAwayMessage });
    }
  }
  return { created, conversation: { id }, message: firstMessage?.message, body: { id,
    ...(firstMessage ? {
      message: firstMessage.message,
      ...(firstMessage.autoAwayMessage ? { autoAwayMessage: firstMessage.autoAwayMessage } : {}),
      ...(firstMessage.warningCode ? { warningCode: firstMessage.warningCode } : {})
    } : {}) } };
}
module.exports = { createEventConversation };
