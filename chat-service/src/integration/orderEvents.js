const { randomUUID } = require('node:crypto');
const { Kafka, logLevel } = require('kafkajs');
const { database } = require('../config/dependencies');
const { emitConversation, emitConversationUpdated } = require('../realtime/realtime');
const { log } = require('../observability/logger');

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
let consumer;
let ready = false;
let stopping = false;
let retryTimer;
let starting;
let enabled = false;

async function processOrderEvent(envelope) {
  if (envelope.eventType !== 'registration.confirmed') return;
  let eventId = envelope.eventId;
  let attendeeId = envelope.payload?.attendee?.id;
  let contextId = envelope.payload?.event?.id;
  if (![eventId, attendeeId, contextId].every(value => typeof value === 'string' && uuid.test(value))) {
    throw new Error('Invalid registration.confirmed event');
  }
  eventId = eventId.toLowerCase();
  attendeeId = attendeeId.toLowerCase();
  contextId = contextId.toLowerCase();
  const client = await database.connect();
  let message, conversationId;
  try {
    await client.query('BEGIN');
    const accepted = await client.query(`INSERT INTO inbox_events (id,event_id,event_type)
      VALUES ($1,$2,$3) ON CONFLICT (event_id) DO NOTHING RETURNING id`,
    [randomUUID(), eventId, 'registration.confirmed']);
    if (accepted.rowCount) {
      await client.query('SELECT pg_advisory_xact_lock(hashtextextended($1, 0))', [`event-attendee:${attendeeId}`]);
      const found = await client.query(`SELECT c.id FROM conversations c JOIN conversation_participants p
        ON p.conversation_id=c.id AND p.user_id=$2 AND p.role='ATTENDEE' AND p.left_at IS NULL
        WHERE c.type='HUMAN_CHAT' AND c.context_type='EVENT' AND c.context_id=$1 AND c.initiator_id=$2 FOR UPDATE OF c`, [contextId, attendeeId]);
      if (found.rowCount) {
        conversationId = found.rows[0].id;
        const current = await client.query(`SELECT participant_badge FROM conversation_participants
          WHERE conversation_id=$1 AND user_id=$2`, [conversationId, attendeeId]);
        let upgraded = { rowCount: 0 };
        if (current.rows[0]?.participant_badge === 'PRE_SALE') {
          const { getAttendeeStatus } = require('./attendeeContextClient');
          const status = await getAttendeeStatus(contextId, attendeeId);
          upgraded = await client.query(`UPDATE conversation_participants SET participant_badge='TICKET_HOLDER', registration_code=$3
            WHERE conversation_id=$1 AND user_id=$2 AND participant_badge='PRE_SALE' RETURNING user_id`,
          [conversationId, attendeeId, status.registrationCode]);
        }
        if (upgraded.rowCount) {
          const body = 'Khách hàng đã mua vé thành công cho sự kiện này.';
          const sequence = await client.query(`UPDATE conversations SET last_message_seq=last_message_seq+1,
            last_message_at=NOW(), last_message_preview=$2, updated_at=NOW() WHERE id=$1 RETURNING last_message_seq`, [conversationId, body]);
          const inserted = await client.query(`INSERT INTO messages
            (id,conversation_id,seq,sender_id,sender_role,client_message_id,kind,body)
            VALUES ($1,$2,$3,'SYSTEM','SYSTEM',$4,'SYSTEM',$5)
            RETURNING id,conversation_id,seq,sender_id,sender_role,client_message_id,kind,body,payload,moderation_status,created_at`,
          [randomUUID(), conversationId, sequence.rows[0].last_message_seq, `registration:${eventId}`, body]);
          message = inserted.rows[0];
        }
      }
    }
    await client.query('COMMIT');
  } catch (error) {
    await client.query('ROLLBACK');
    throw error;
  } finally { client.release(); }
  if (message) {
    await Promise.allSettled([
      emitConversation(conversationId, 'message:new', { message }),
      emitConversationUpdated(conversationId)
    ]);
  }
}

async function startOrderEvents() {
  enabled = true;
  stopping = false;
  starting = connectOrderEvents();
}

async function connectOrderEvents() {
  const brokers = (process.env.KAFKA_BROKERS || 'localhost:9092').split(',').map(value => value.trim()).filter(Boolean);
  const kafka = new Kafka({ clientId: 'chat-service', brokers, logLevel: logLevel.ERROR });
  consumer = kafka.consumer({ groupId: process.env.CHAT_ORDER_EVENTS_GROUP || 'chat-service-order-v1' });
  consumer.on(consumer.events.GROUP_JOIN, () => { ready = true; });
  consumer.on(consumer.events.CRASH, event => {
    ready = false;
    if (!stopping && !event.payload.restart) {
      retryTimer = setTimeout(() => { starting = connectOrderEvents(); }, 5000);
    }
  });
  consumer.on(consumer.events.DISCONNECT, () => { ready = false; });
  try {
    await consumer.connect();
    if (stopping) { await consumer.disconnect(); return; }
    await consumer.subscribe({ topic: process.env.ORDER_EVENTS_TOPIC || 'prestige-planner.order.events.v1', fromBeginning: true });
    await consumer.run({ eachMessage: async ({ message }) => {
      if (!message.value) throw new Error('Missing order event payload');
      await processOrderEvent(JSON.parse(message.value.toString('utf8')));
    } });
    log('info', 'order.events.consumer.started');
  } catch (error) {
    ready = false;
    log('error', 'order.events.consumer.failed', { error: error.message });
    try { await consumer.disconnect(); } catch (_) { /* already disconnected */ }
    if (!stopping) retryTimer = setTimeout(() => { starting = connectOrderEvents(); }, 5000);
  }
}

async function stopOrderEvents() {
  stopping = true;
  clearTimeout(retryTimer);
  if (starting) await starting;
  if (consumer) await consumer.disconnect();
  consumer = undefined;
  ready = false;
}

function orderEventsReady() { return ready; }
function orderEventsEnabled() { return enabled; }

module.exports = { processOrderEvent, startOrderEvents, stopOrderEvents, orderEventsReady, orderEventsEnabled };
