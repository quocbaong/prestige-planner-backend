const express = require('express');
const { randomUUID } = require('node:crypto');
const { fail } = require('./errors');
const { validateKey, hashBody } = require('./idempotency');
const { cancelActiveRun } = require('./runActions');
const { createEventConversation } = require('../domain/eventConversation');

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const topics = ['TICKET_INFO', 'EVENT_PROGRAM', 'REFUND_SUPPORT', 'OTHER'];
const invalid = () => fail(422, 'AI_INPUT_INVALID', 'Invalid handover request');
function projection(row) {
  return { operationId: row.id, sourceConversationId: row.source_conversation_id,
    targetConversationId: row.target_conversation_id, targetMessageId: row.target_message_id,
    messageSent: row.status === 'DELIVERED', status: row.status, version: row.version, errorCode: row.error_code };
}
async function owner(db, req) {
  const actor = req.auth?.userId;
  if (!actor || typeof actor !== 'string') throw fail(401, 'AUTHENTICATION_REQUIRED', 'Authentication required');
  if (!uuid.test(req.params.id)) throw invalid();
  const found = await db.query(`SELECT p.role FROM conversations c JOIN conversation_participants p ON p.conversation_id=c.id
    WHERE c.id=$1 AND c.type='AI_CHAT' AND c.ai_owner_id=$2 AND p.user_id=$2 AND p.left_at IS NULL`, [req.params.id, actor]);
  if (!found.rowCount) throw fail(404, 'RESOURCE_NOT_FOUND', 'Resource not found');
  if (String(req.auth.role || '').toUpperCase() !== 'ATTENDEE' || found.rows[0].role !== 'ATTENDEE') throw fail(403, 'FORBIDDEN', 'Attendee required');
  return actor;
}
function createRouter({ database, createEvent = createEventConversation, cancel = cancelActiveRun }) {
  const router = express.Router();
  const route = fn => (req, res, next) => Promise.resolve(fn(req, res)).catch(next);
  router.post('/conversations/:id/handover', route(async (req, res) => {
    const actor = await owner(database, req);
    const key = validateKey(req.get('Idempotency-Key'));
    const body = req.body;
    if (!body || typeof body !== 'object' || Array.isArray(body) || Object.keys(body).sort().join(',') !== 'eventId,shareSummary,summary,topic' ||
        !uuid.test(body.eventId || '') || !topics.includes(body.topic) || body.shareSummary !== true ||
        typeof body.summary !== 'string' || !body.summary.trim() || body.summary.length > 2000) throw invalid();
    const source = req.params.id.toLowerCase();
    const hash = hashBody({ sourceConversationId: source, ...body });
    const client = await database.connect();
    const lock = JSON.stringify(['handover', actor, key]);
    let locked = false;
    try {
      await client.query('SELECT pg_advisory_lock(hashtextextended($1, 0))', [lock]); locked = true;
      let result = await client.query('SELECT * FROM ai_handover_operations WHERE caller_id=$1 AND idempotency_key=$2', [actor, key]);
      let row = result.rows[0], created = !row;
      if (row && row.request_hash !== hash) throw fail(409, 'IDEMPOTENCY_CONFLICT', 'Idempotency key already used with a different request');
      if (!row) {
        result = await client.query(`INSERT INTO ai_handover_operations (id,caller_id,idempotency_key,request_hash,source_conversation_id,event_id,topic,client_message_id,status)
          VALUES ($1,$2,$3,$4,$5,$6,$7,$8,'PENDING') RETURNING *`, [randomUUID(), actor, key, hash, source, body.eventId.toLowerCase(), body.topic, randomUUID()]);
        row = result.rows[0];
      }
      if (row.status === 'FAILED') throw fail(row.error_code === 'PRE_SALE_DAILY_LIMIT' ? 429 : 409, row.error_code, 'Handover unavailable');
      if (row.status !== 'DELIVERED') {
        await cancel(database, source, actor);
        if (!row.target_conversation_id) {
          try {
            const target = await createEvent(req, actor, body.eventId, body.topic, undefined, { requireEligible: true });
            result = await client.query("UPDATE ai_handover_operations SET target_conversation_id=$2,status='CONVERSATION_CREATED',version=version+1,updated_at=NOW() WHERE id=$1 RETURNING *", [row.id, target.conversation.id]);
            row = result.rows[0];
          } catch (error) {
            if (['PRE_SALE_DAILY_LIMIT', 'EVENT_UNAVAILABLE_FOR_CHAT', 'EVENT_NOT_FOUND', 'CONVERSATION_CLOSED', 'FORBIDDEN'].includes(error.code)) {
              const code = error.code === 'PRE_SALE_DAILY_LIMIT' ? error.code : 'HANDOVER_UNAVAILABLE';
              await client.query("UPDATE ai_handover_operations SET status='FAILED',error_code=$2,version=version+1,updated_at=NOW() WHERE id=$1", [row.id, code]);
              throw fail(code === 'PRE_SALE_DAILY_LIMIT' ? 429 : 409, code, 'Handover unavailable');
            }
            throw error;
          }
        }
        try {
          const sent = await createEvent(req, actor, body.eventId, body.topic, { kind: 'TEXT', clientMessageId: row.client_message_id, body: body.summary });
          if (sent.conversation.id !== row.target_conversation_id) throw new Error('Target changed');
          result = await client.query("UPDATE ai_handover_operations SET target_message_id=$2,status='DELIVERED',error_code=NULL,version=version+1,updated_at=NOW() WHERE id=$1 RETURNING *", [row.id, sent.message.id]);
          row = result.rows[0];
        } catch (error) {
          if (['EVENT_UNAVAILABLE_FOR_CHAT', 'EVENT_NOT_FOUND', 'CONVERSATION_CLOSED', 'FORBIDDEN'].includes(error.code)) {
            await client.query("UPDATE ai_handover_operations SET status='FAILED',error_code=$2,version=version+1,updated_at=NOW() WHERE id=$1", [row.id, 'HANDOVER_UNAVAILABLE']);
            throw fail(409, 'HANDOVER_UNAVAILABLE', 'Handover unavailable');
          }
          // The stable client message id makes the next POST safe to retry.
        }
      }
      res.status(created ? 201 : 200).json(projection(row));
    } finally {
      if (locked) await client.query('SELECT pg_advisory_unlock(hashtextextended($1, 0))', [lock]);
      client.release();
    }
  }));
  router.get('/conversations/:id/handovers/:operationId', route(async (req, res) => {
    const actor = await owner(database, req);
    if (!uuid.test(req.params.operationId)) throw invalid();
    const result = await database.query('SELECT * FROM ai_handover_operations WHERE id=$1 AND source_conversation_id=$2 AND caller_id=$3', [req.params.operationId, req.params.id, actor]);
    if (!result.rowCount) throw fail(404, 'RESOURCE_NOT_FOUND', 'Resource not found');
    res.json(projection(result.rows[0]));
  }));
  return router;
}
module.exports = { createRouter, projection };
