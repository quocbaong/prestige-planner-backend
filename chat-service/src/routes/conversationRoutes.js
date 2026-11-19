const express = require('express');
const { database } = require('../config/dependencies');
const { randomUUID } = require('node:crypto');
const { emitConversation, emitConversationUpdated } = require('../realtime/realtime');
const { log } = require('../observability/logger');
const { participantsProjection, slaProjection } = require('../domain/conversationProjection');
const { enrichAttachmentMessage, registerAttachmentAndModerationRoutes } = require('./moderationAndAttachmentRoutes');
const { registerProductivityRoutes } = require('./productivityRoutes');
const aiHistory = require('../ai/history');

function publish(id, event, payload, except) {
  emitConversation(id, event, payload, except).catch(error => log('error', 'realtime.emit.failed', { error: error.message }));
}
function publishUpdate(id) {
  emitConversationUpdated(id).catch(error => log('error', 'realtime.emit.failed', { error: error.message }));
}

const router = express.Router();
const uuidPattern = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function fail(status, code, message) {
  const error = new Error(message);
  error.status = status;
  error.code = code;
  return error;
}
function asyncRoute(handler) {
  return (req, res, next) => Promise.resolve(handler(req, res)).catch(next);
}
function userId(req) {
  if (typeof req.auth?.userId !== 'string' || !req.auth.userId || req.auth.userId.length > 64) {
    throw fail(401, 'AUTHENTICATION_REQUIRED', 'Token does not identify a user');
  }
  return req.auth.userId;
}
function conversationId(req) {
  if (!uuidPattern.test(req.params.id)) throw fail(400, 'INVALID_REQUEST', 'Invalid conversation id');
  return req.params.id;
}
function positiveInteger(value, name, fallback, max) {
  if (value === undefined) return fallback;
  if (typeof value !== 'string' || !/^[0-9]+$/.test(value)) throw fail(400, 'INVALID_REQUEST', `Invalid ${name}`);
  const number = Number(value);
  if (!Number.isSafeInteger(number) || number < 1 || number > max) throw fail(400, 'INVALID_REQUEST', `Invalid ${name}`);
  return number;
}
function validateMessage(value) {
  if (!value || typeof value !== 'object' || Array.isArray(value) ||
      typeof value.clientMessageId !== 'string' || !value.clientMessageId.trim() || value.clientMessageId.length > 64 ||
      value.kind !== 'TEXT' || typeof value.body !== 'string' || !value.body.trim() || value.body.length > 50000) {
    throw fail(400, 'INVALID_REQUEST', 'Invalid message');
  }
  return value;
}
async function requireParticipant(client, id, actor) {
  const result = await client.query(`SELECT c.*, p.role AS participant_role, p.participant_badge, p.last_read_seq, p.muted, p.pinned_at,
    ${slaProjection}
    FROM conversations c JOIN conversation_participants p ON p.conversation_id = c.id
    WHERE c.id = $1 AND p.user_id = $2 AND p.left_at IS NULL`, [id, actor]);
  if (!result.rowCount) throw fail(403, 'FORBIDDEN', 'Not a participant of this conversation');
  return result.rows[0];
}
async function requireHumanParticipant(client, id, actor) {
  const conversation = await requireParticipant(client, id, actor);
  if (conversation.type !== 'HUMAN_CHAT') throw fail(400, 'INVALID_REQUEST', 'Unsupported conversation type');
  return conversation;
}

router.get('/unread-count', asyncRoute(async (req, res) => {
  const result = await database.query(`SELECT
      count(*)::int AS count,
      count(DISTINCT m.conversation_id)::int AS conversation_count
    FROM messages m
    JOIN conversation_participants p ON p.conversation_id = m.conversation_id
    JOIN conversations c ON c.id = m.conversation_id
    WHERE c.type = 'HUMAN_CHAT' AND p.user_id = $1 AND p.left_at IS NULL AND m.seq > p.last_read_seq AND m.sender_id <> p.user_id`, [userId(req)]);
  res.json({
    unreadCount: result.rows[0].count,
    unreadConversationCount: result.rows[0].conversation_count,
  });
}));

router.get('/vendors/:vendorId/sla-metrics', asyncRoute(async (req, res) => {
  userId(req);
  const vendorId = req.params.vendorId;
  if (!vendorId || vendorId.length > 64) throw fail(400, 'INVALID_REQUEST', 'Invalid vendor id');
  const result = await database.query('SELECT response_rate,avg_response_minutes FROM vendor_sla_metrics WHERE vendor_id=$1', [vendorId]);
  res.json({ vendorId, vendorResponseRate: result.rows[0]?.response_rate ?? 100,
    vendorAvgResponseMinutes: result.rows[0]?.avg_response_minutes ?? null });
}));

router.post('/admin/messages/:id/redact', asyncRoute(async (req, res) => {
  const actor = userId(req);
  if (!['ADMIN', 'ROLE_ADMIN'].includes(String(req.auth.role || '').toUpperCase())) throw fail(403, 'FORBIDDEN', 'Admin role required');
  const id = conversationId(req);
  const reason = req.body?.reason;
  if (typeof reason !== 'string' || reason.trim().length < 10 || reason.length > 2000) {
    throw fail(400, 'INVALID_REQUEST', 'Reason must contain at least 10 characters');
  }
  const replacement = '[Tin nhắn đã bị Quản trị viên ẩn do vi phạm tiêu chuẩn cộng đồng]';
  const client = await database.connect();
  let message;
  try {
    await client.query('BEGIN');
    const result = await client.query(`UPDATE messages SET original_body=COALESCE(original_body,body), body=$2,
      moderation_status='REDACTED', redacted_by=$3, redacted_at=NOW()
      WHERE id=$1 AND moderation_status <> 'REDACTED' RETURNING conversation_id,seq,body`, [id, replacement, actor]);
    if (!result.rowCount) {
      const exists = await client.query('SELECT 1 FROM messages WHERE id=$1', [id]);
      throw exists.rowCount ? fail(409, 'MESSAGE_ALREADY_REDACTED', 'Message has already been redacted') : fail(404, 'MESSAGE_NOT_FOUND', 'Message not found');
    }
    message = result.rows[0];
    await client.query(`UPDATE conversations SET last_message_preview=$3 WHERE id=$1 AND last_message_seq=$2`,
      [message.conversation_id, message.seq, replacement]);
    await client.query(`UPDATE message_reports SET status='RESOLVED', resolved_by=$2, resolved_at=NOW()
      WHERE message_id=$1 AND status='OPEN'`, [id, actor]);
    await client.query(`INSERT INTO chat_audit_logs (id,actor_id,actor_role,action,target_type,target_id,metadata,correlation_id)
      VALUES ($1,$2,'ADMIN','MESSAGE_REDACTED','MESSAGE',$3,$4,$5)`,
    [randomUUID(), actor, id, JSON.stringify({ reason: reason.trim() }), req.correlationId]);
    await client.query('COMMIT');
  } catch (error) { await client.query('ROLLBACK'); throw error; }
  finally { client.release(); }
  publish(message.conversation_id, 'message:redacted', { messageId: id, body: message.body });
  publishUpdate(message.conversation_id);
  res.json({ messageId: id, body: message.body });
}));

router.post('/admin/conversations/:id/sla/cancel-spam', asyncRoute(async (req, res) => {
  const actor = userId(req);
  if (!['ADMIN', 'ROLE_ADMIN'].includes(String(req.auth.role || '').toUpperCase())) throw fail(403, 'FORBIDDEN', 'Admin role required');
  const id = conversationId(req);
  const client = await database.connect();
  let changed;
  try {
    await client.query('BEGIN');
    const tracker = await client.query('SELECT vendor_id,status FROM vendor_sla_trackers WHERE conversation_id=$1 FOR UPDATE', [id]);
    if (!tracker.rowCount) throw fail(404, 'SLA_TRACKER_NOT_FOUND', 'SLA tracker not found');
    changed = tracker.rows[0].status !== 'CANCELLED_SPAM';
    if (changed) {
      await client.query("UPDATE vendor_sla_trackers SET status='CANCELLED_SPAM' WHERE conversation_id=$1", [id]);
      await client.query(`INSERT INTO chat_audit_logs (id,actor_id,actor_role,action,target_type,target_id,correlation_id)
        VALUES ($1,$2,'ADMIN','SLA_CANCELLED_SPAM','CONVERSATION',$3,$4)`, [randomUUID(), actor, id, req.correlationId]);
      await require('../domain/vendorSla').recordMetrics(client, tracker.rows[0].vendor_id);
    }
    await client.query('COMMIT');
  } catch (error) { await client.query('ROLLBACK'); throw error; }
  finally { client.release(); }
  if (changed) publishUpdate(id);
  res.json({ conversationId: id, status: 'CANCELLED_SPAM', changed });
}));

router.post('/conversations', asyncRoute(async (req, res) => {
  const actor = userId(req);
  const { contextType, contextId, initialMessage, topic } = req.body || {};
  if (contextType === 'EVENT') {
    return createEventConversation(req, res, actor, contextId, topic, initialMessage);
  }
  if (!['SERVICE', 'BOOKING'].includes(contextType) || typeof contextId !== 'string' ||
      !contextId.trim() || contextId.length > 64 || contextId !== contextId.trim()) {
    throw fail(400, 'INVALID_REQUEST', 'Invalid conversation context');
  }
  if (initialMessage !== undefined) validateMessage(initialMessage);
  const { verifyContext } = require('../integration/marketplaceClient');
  const context = await verifyContext({ contextType, contextId, requesterId: actor, requesterRole: req.auth.role || '' });
  const pairKey = JSON.stringify([contextType, contextId, ...[context.organizerId, context.vendorId].sort()]);
  const id = randomUUID();
  const client = await database.connect();
  try {
    await client.query('BEGIN');
    if (initialMessage !== undefined) {
      // Match the lock order used by normal message sends.
      await client.query('SELECT pg_advisory_xact_lock(hashtextextended($1, 0))', [`chat-sender:${actor}`]);
    }
    const created = await client.query(`INSERT INTO conversations
      (id, context_type, context_id, stage, title, initiator_id, vendor_id, organizer_id, event_id, pair_key)
      VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10) ON CONFLICT (pair_key) DO NOTHING RETURNING id`,
    [id, contextType, contextId, context.contactUnlocked ? 'BOOKED' : 'INQUIRY', context.title || null,
      actor, context.vendorId, context.organizerId, context.eventId || null, pairKey]);
    let actualId = id;
    if (created.rowCount) {
      const organizerName = String(context.organizerName || (actor === context.organizerId ? req.auth.fullName : '') || 'Organizer').slice(0, 120);
      const vendorName = String(context.vendorName || (actor === context.vendorId ? req.auth.fullName : '') || 'Vendor').slice(0, 120);
      await client.query(`INSERT INTO conversation_participants (conversation_id,user_id,role,display_name)
        VALUES ($1,$2,'ORGANIZER',$3),($1,$4,'VENDOR',$5)`, [id, context.organizerId, organizerName, context.vendorId, vendorName]);
    } else {
      const existing = await client.query("SELECT id FROM conversations WHERE pair_key=$1 AND type='HUMAN_CHAT'", [pairKey]);
      actualId = existing.rows[0].id;
    }
    let firstMessage;
    if (initialMessage !== undefined) {
      const { sendMessageInTransaction } = require('../domain/sendMessage');
      firstMessage = await sendMessageInTransaction(client, {
        conversationId: actualId, actor, clientMessageId: initialMessage.clientMessageId,
        body: initialMessage.body, shouldMask: contextType !== 'BOOKING' || context.contactUnlocked !== true,
        correlationId: req.correlationId
      });
    }
    await client.query('COMMIT');
    if (created.rowCount || firstMessage?.created) publishUpdate(actualId);
    if (firstMessage?.created) {
      publish(actualId, 'message:new', { message: firstMessage.message }, actor);
      if (firstMessage.autoAwayMessage) {
        publish(actualId, 'message:new', { message: firstMessage.autoAwayMessage });
      }
    }
    res.status(created.rowCount ? 201 : 200).json({ id: actualId,
      ...(firstMessage ? {
        message: firstMessage.message,
        ...(firstMessage.autoAwayMessage ? { autoAwayMessage: firstMessage.autoAwayMessage } : {}),
        ...(firstMessage.warningCode ? { warningCode: firstMessage.warningCode } : {})
      } : {}) });
  } catch (error) {
    await client.query('ROLLBACK');
    throw error;
  } finally { client.release(); }
}));

async function createEventConversation(req, res, actor, eventId, topic, initialMessage) {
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
      if ((!event.isApproved || event.status !== 'PUBLISHED') && !(conversation.stage === 'ARCHIVED' && initialMessage === undefined)) {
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
  return res.status(created ? 201 : 200).json({ id,
    ...(firstMessage ? {
      message: firstMessage.message,
      ...(firstMessage.autoAwayMessage ? { autoAwayMessage: firstMessage.autoAwayMessage } : {}),
      ...(firstMessage.warningCode ? { warningCode: firstMessage.warningCode } : {})
    } : {}) });
}

router.get('/conversations', asyncRoute(async (req, res) => {
  const actor = userId(req);
  const limit = positiveInteger(req.query.limit, 'limit', 50, 100);
  const type = req.query.type === undefined ? 'HUMAN_CHAT' : req.query.type;
  if (!['HUMAN_CHAT', 'AI_CHAT'].includes(type)) throw fail(400, 'INVALID_REQUEST', 'Invalid conversation type');
  const filter = req.query.filter || 'all';
  if (!['all', 'unread', 'pinned', 'open', 'ticket_holder', 'pre_sale'].includes(filter)) throw fail(400, 'INVALID_REQUEST', 'Invalid filter');
  let cursor = null;
  if (req.query.cursor !== undefined) {
    try {
      cursor = JSON.parse(Buffer.from(req.query.cursor, 'base64url').toString('utf8'));
      if (!cursor || !uuidPattern.test(cursor.id) || !Number.isFinite(Date.parse(cursor.at)) || (cursor.type || 'HUMAN_CHAT') !== type) throw new Error();
    } catch (_) { throw fail(400, 'INVALID_REQUEST', 'Invalid cursor'); }
  }
  const result = await database.query(`SELECT c.id, c.type, c.kind, c.context_type, c.context_id, c.stage,
      c.handling_status, c.topic, c.title, c.vendor_id, c.organizer_id, c.last_message_seq, c.last_message_at, c.last_message_preview,
      c.created_at, ${type === 'AI_CHAT' ? 'c.ai_context, c.locale, c.ai_lifecycle, c.version,' : ''} to_char(COALESCE(c.last_message_at, c.created_at) AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"') AS cursor_at,
      p.last_read_seq, p.pinned_at, p.muted,
      ${participantsProjection},
      (SELECT count(*)::int FROM messages m WHERE m.conversation_id = c.id AND m.seq > p.last_read_seq AND (m.sender_role = 'AI_ASSISTANT' OR m.sender_id <> p.user_id)) AS unread_count
    FROM conversations c JOIN conversation_participants p ON p.conversation_id = c.id
    WHERE p.user_id = $1 AND p.left_at IS NULL AND c.type = $6
      AND ($2::text <> 'pinned' OR p.pinned_at IS NOT NULL)
      AND ($2::text <> 'unread' OR EXISTS (SELECT 1 FROM messages m WHERE m.conversation_id = c.id AND m.seq > p.last_read_seq AND (m.sender_role = 'AI_ASSISTANT' OR m.sender_id <> p.user_id)))
      AND ($2::text NOT IN ('open', 'ticket_holder', 'pre_sale') OR (c.type = 'HUMAN_CHAT' AND c.context_type = 'EVENT' AND p.role = 'ORGANIZER'))
      AND ($2::text <> 'open' OR c.handling_status = 'OPEN')
      AND ($2::text NOT IN ('ticket_holder', 'pre_sale') OR EXISTS (
        SELECT 1 FROM conversation_participants attendee WHERE attendee.conversation_id = c.id
          AND attendee.role = 'ATTENDEE' AND attendee.left_at IS NULL AND attendee.participant_badge = UPPER($2)))
      AND ($3::timestamptz IS NULL OR (COALESCE(c.last_message_at, c.created_at), c.id) < ($3::timestamptz, $4::uuid))
    ORDER BY COALESCE(c.last_message_at, c.created_at) DESC, c.id DESC LIMIT $5`,
  [actor, filter, cursor?.at || null, cursor?.id || null, limit + 1, type]);
  const hasMore = result.rows.length > limit;
  const conversations = result.rows.slice(0, limit).map(row => type === 'AI_CHAT' ? { ...row, ...aiHistory.conversationFields(row) } : row);
  const last = conversations[conversations.length - 1];
  const nextCursor = hasMore ? Buffer.from(JSON.stringify({ at: last.cursor_at, id: last.id, type })).toString('base64url') : null;
  res.json({ conversations, nextCursor, hasMore });
}));

router.get('/conversations/:id', asyncRoute(async (req, res) => {
  const id = conversationId(req);
  const actor = userId(req);
  const conversation = await requireParticipant(database, id, actor);
  const participants = await database.query(`SELECT user_id, role, participant_badge, registration_code, display_name, avatar_url,
    last_read_seq, last_delivered_seq, joined_at FROM conversation_participants WHERE conversation_id = $1 AND left_at IS NULL`, [id]);
  if (conversation.type === 'AI_CHAT') {
    return res.json({ conversation: { ...conversation, ...aiHistory.conversationFields(conversation) },
      participants: participants.rows, activeAiRun: await aiHistory.activeRun(database, id) });
  }
  const blocks = await database.query(`SELECT b.blocker_id, b.blocked_id FROM user_blocks b
    JOIN conversation_participants p ON p.conversation_id = $1 AND p.left_at IS NULL AND p.user_id <> $2
    WHERE (b.blocker_id = $2 AND b.blocked_id = p.user_id)
       OR (b.blocker_id = p.user_id AND b.blocked_id = $2)`, [id, actor]);
  const blockStatus = {
    blockedByMe: blocks.rows.some(row => row.blocker_id === actor),
    blockedByPartner: blocks.rows.some(row => row.blocked_id === actor),
  };
  res.json({ conversation, participants: participants.rows, blockStatus });
}));

router.get('/conversations/:id/messages', asyncRoute(async (req, res) => {
  const id = conversationId(req);
  const conversation = await requireParticipant(database, id, userId(req));
  const limit = positiveInteger(req.query.limit, 'limit', 50, 100);
  if (req.query.sinceSeq !== undefined) {
    if (req.query.beforeSeq !== undefined || typeof req.query.sinceSeq !== 'string' ||
        !/^[0-9]+$/.test(req.query.sinceSeq) || !Number.isSafeInteger(Number(req.query.sinceSeq))) {
      throw fail(400, 'INVALID_REQUEST', 'Invalid sinceSeq');
    }
    const result = await database.query(`SELECT id, conversation_id, seq, sender_id, sender_role, client_message_id,
      kind, body, payload, moderation_status, created_at${conversation.type === 'AI_CHAT' ? ', content_status, content_access_refs' : ''} FROM messages
      WHERE conversation_id = $1 AND seq > $2::bigint ORDER BY seq ASC LIMIT $3`,
    [id, req.query.sinceSeq, limit + 1]);
    const hasMore = result.rows.length > limit;
    const rows = result.rows.slice(0, limit);
    const messages = conversation.type === 'AI_CHAT' ? await aiHistory.messagesWithTurns(database, id, rows) : await Promise.all(rows.map(enrichAttachmentMessage));
    return res.json({ messages, hasMore, nextSinceSeq: hasMore ? messages[messages.length - 1].seq : null });
  }
  const before = positiveInteger(req.query.beforeSeq, 'beforeSeq', null, Number.MAX_SAFE_INTEGER);
  const result = await database.query(`SELECT id, conversation_id, seq, sender_id, sender_role, client_message_id,
    kind, body, payload, moderation_status, created_at${conversation.type === 'AI_CHAT' ? ', content_status, content_access_refs' : ''} FROM messages
    WHERE conversation_id = $1 AND ($2::bigint IS NULL OR seq < $2) ORDER BY seq DESC LIMIT $3`, [id, before, limit + 1]);
  const hasMore = result.rows.length > limit;
  const rows = result.rows.slice(0, limit);
  const messages = conversation.type === 'AI_CHAT' ? await aiHistory.messagesWithTurns(database, id, rows) : await Promise.all(rows.map(enrichAttachmentMessage));
  res.json({ messages, hasMore, nextBeforeSeq: hasMore ? messages[messages.length - 1].seq : null });
}));

router.post('/conversations/:id/messages', asyncRoute(async (req, res) => {
  const id = conversationId(req);
  const actor = userId(req);
  const typeResult = await database.query('SELECT type FROM conversations WHERE id=$1', [id]);
  if (typeResult.rows[0]?.type === 'AI_CHAT') {
    const conversation = await requireParticipant(database, id, actor);
    try {
      const { sendAiMessage } = require('../ai/aiSend');
      const aiClient = require('../ai/aiClient');
      const { aiChatEnabled } = require('../config/environment');
      const { emitToAiOwner } = require('../realtime/realtime');
      const role = String(req.auth.role || '').toUpperCase().replace(/^ROLE_/, '');
      const result = await sendAiMessage(database, { conversation, actor, role, body: req.body,
        correlationId: req.correlationId, enabled: aiChatEnabled, aiClient, requireParticipant });
      if (result.created) {
        const emit = (event, payload) => emitToAiOwner(id, event, payload).catch(() => {});
        emit('message:new', { message: result.message });
        emit('ai:status', require('../ai/projection').aiStatusEvent(id, result.aiRun));
      }
      return res.status(result.created ? 201 : 200).json({ message: result.message, aiRun: result.aiRun, correlationId: req.correlationId });
    } catch (error) {
      if (!error.aiError) throw error;
      if (error.retryAfter !== undefined) res.set('Retry-After', String(error.retryAfter));
      return res.status(error.status).json({ code: error.code, message: error.message, correlationId: req.correlationId, details: error.details || [] });
    }
  }
  const { clientMessageId, body } = validateMessage(req.body);
  const conversation = await requireParticipant(database, id, actor);
  if (conversation.type !== 'HUMAN_CHAT') throw fail(400, 'INVALID_REQUEST', 'Unsupported conversation type');
  let shouldMask = true;
  if (conversation.context_type === 'BOOKING') {
    try {
      const { verifyContext } = require('../integration/marketplaceClient');
      const context = await verifyContext({ contextType: 'BOOKING', contextId: conversation.context_id,
        requesterId: actor, requesterRole: req.auth.role || '' });
      if (context.organizerId !== conversation.organizer_id || context.vendorId !== conversation.vendor_id) {
        throw fail(403, 'FORBIDDEN', 'Booking participants changed');
      }
      shouldMask = context.contactUnlocked !== true;
    } catch (error) {
      if (error.status !== 503) throw error;
      // Failure to verify a deposit always keeps the filter enabled.
    }
  }
  const { sendMessage } = require('../domain/sendMessage');
  const result = await sendMessage(database, { conversationId: id, actor, clientMessageId, body, shouldMask, correlationId: req.correlationId });
  if (result.created) {
    publish(id, 'message:new', { message: result.message }, actor);
    if (result.autoAwayMessage) {
      publish(id, 'message:new', { message: result.autoAwayMessage });
    }
    publishUpdate(id);
  }
  res.status(result.created ? 201 : 200).json({
    message: result.message,
    ...(result.autoAwayMessage ? { autoAwayMessage: result.autoAwayMessage } : {}),
    ...(result.warningCode ? { warningCode: result.warningCode } : {}),
  });
}));

router.post('/conversations/:id/read', asyncRoute(async (req, res) => {
  const id = conversationId(req);
  const actor = userId(req);
  const seq = req.body?.seq;
  if (!Number.isSafeInteger(seq) || seq < 0) throw fail(400, 'INVALID_REQUEST', 'Invalid read sequence');
  await requireParticipant(database, id, actor);
  const updated = await database.query(`UPDATE conversation_participants p SET last_read_seq = GREATEST(p.last_read_seq, $3)
    FROM conversations c WHERE p.conversation_id = c.id AND p.conversation_id = $1 AND p.user_id = $2
      AND p.left_at IS NULL AND $3 <= c.last_message_seq RETURNING p.last_read_seq`, [id, actor, seq]);
  if (!updated.rowCount) throw fail(400, 'INVALID_REQUEST', 'Read sequence exceeds conversation');
  publish(id, 'conversation:read', { conversationId: id, userId: actor, seq: Number(updated.rows[0].last_read_seq) }, actor);
  publishUpdate(id);
  res.json({ lastReadSeq: updated.rows[0].last_read_seq });
}));

router.patch('/conversations/:id/participants/me', asyncRoute(async (req, res) => {
  const id = conversationId(req);
  const actor = userId(req);
  const { pinned, muted } = req.body || {};
  if ((pinned === undefined && muted === undefined) || (pinned !== undefined && typeof pinned !== 'boolean') ||
      (muted !== undefined && typeof muted !== 'boolean')) throw fail(400, 'INVALID_REQUEST', 'Invalid participant settings');
  await requireParticipant(database, id, actor);
  const result = await database.query(`UPDATE conversation_participants SET
    pinned_at = CASE WHEN $3::boolean IS NULL THEN pinned_at WHEN $3 THEN COALESCE(pinned_at, NOW()) ELSE NULL END,
    muted = COALESCE($4::boolean, muted) WHERE conversation_id = $1 AND user_id = $2 AND left_at IS NULL
    RETURNING pinned_at, muted`, [id, actor, pinned ?? null, muted ?? null]);
  publishUpdate(id);
  res.json(result.rows[0]);
}));

router.patch('/conversations/:id/handling-status', asyncRoute(async (req, res) => {
  const id = conversationId(req);
  const actor = userId(req);
  const { handlingStatus } = req.body || {};
  if (!['OPEN', 'ANSWERED', 'RESOLVED'].includes(handlingStatus)) {
    throw fail(400, 'INVALID_REQUEST', 'Invalid handling status');
  }
  const conversation = await requireParticipant(database, id, actor);
  if (conversation.type !== 'HUMAN_CHAT' || conversation.context_type !== 'EVENT' || conversation.participant_role !== 'ORGANIZER') {
    throw fail(403, 'FORBIDDEN', 'Only the event organizer can update handling status');
  }
  const result = await database.query(`UPDATE conversations SET handling_status=$2, updated_at=NOW()
    WHERE id=$1 AND stage <> 'ARCHIVED' RETURNING handling_status`, [id, handlingStatus]);
  if (!result.rowCount) throw fail(409, 'CONVERSATION_ARCHIVED', 'Conversation is archived');
  publishUpdate(id);
  res.json({ handlingStatus: result.rows[0].handling_status });
}));

registerAttachmentAndModerationRoutes(router, {
  asyncRoute,
  userId,
  conversationId,
  requireParticipant: requireHumanParticipant,
  positiveInteger,
  uuidPattern,
  fail,
  publish,
  publishUpdate,
});

registerProductivityRoutes(router, {
  asyncRoute,
  userId,
  uuidPattern,
  fail,
});

module.exports = { router, userId, conversationId, requireParticipant: requireHumanParticipant, asyncRoute, fail };
