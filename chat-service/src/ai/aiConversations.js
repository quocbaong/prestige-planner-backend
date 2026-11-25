const express = require('express');
const { randomUUID } = require('node:crypto');
const { fail } = require('./errors');
const idempotency = require('./idempotency');

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const object = value => value && typeof value === 'object' && !Array.isArray(value);
function invalid() { throw fail(422, 'AI_INPUT_INVALID', 'Invalid AI request'); }
function createBody(body) {
  if (!object(body) || Object.keys(body).some(k => !['context', 'locale'].includes(k))) invalid();
  if (body.locale !== undefined && !['vi-VN', 'en-US'].includes(body.locale)) invalid();
  if (body.context !== undefined && (!object(body.context) || Object.keys(body.context).some(k => !['type', 'eventId'].includes(k)) ||
      body.context.type !== 'EVENT' || typeof body.context.eventId !== 'string' || !uuid.test(body.context.eventId))) invalid();
  return { context: body.context === undefined ? null : { type: 'EVENT', eventId: body.context.eventId }, locale: body.locale || 'vi-VN' };
}
function archiveBody(body) {
  if (!object(body) || Object.keys(body).length !== 1 || !Number.isSafeInteger(body.expectedVersion) || body.expectedVersion < 1) invalid();
  return { expectedVersion: body.expectedVersion };
}
function actorFor(req, enabled) {
  if (!enabled) throw fail(503, 'AI_DISABLED', 'AI chat is disabled');
  const actor = req.auth?.userId;
  if (typeof actor !== 'string' || !actor || actor.length > 64) throw fail(401, 'AUTHENTICATION_REQUIRED', 'Authentication required');
  const role = String(req.auth.role || '').toUpperCase().replace(/^ROLE_/, '');
  if (!['ATTENDEE', 'ORGANIZER'].includes(role)) throw fail(403, 'AI_FEATURE_FORBIDDEN', 'AI chat is not available for this role');
  return { actor, role };
}
function projection(row) {
  return { id: row.id, type: 'AI_CHAT', context: row.ai_context, locale: row.locale, aiLifecycle: row.ai_lifecycle,
    version: row.version, createdAt: row.created_at, updatedAt: row.updated_at };
}
async function requireOwner(client, id, actor, lock = false) {
  const result = await client.query(`SELECT c.* FROM conversations c JOIN conversation_participants p ON p.conversation_id=c.id
    WHERE c.id=$1 AND c.type='AI_CHAT' AND c.ai_owner_id=$2 AND p.user_id=$2 AND p.left_at IS NULL${lock ? ' FOR UPDATE OF c' : ''}`, [id, actor]);
  if (!result.rowCount) throw fail(404, 'CONVERSATION_NOT_FOUND', 'Conversation not found');
  return result.rows[0];
}
function createRouter({ database, verifyEvent, enabled, emitUpdate }) {
  const router = express.Router();
  require('./runActions').registerRunActions(router, { database, enabled });
  const route = fn => (req, res, next) => Promise.resolve(fn(req, res)).catch(next);
  router.post('/ai/conversations', route(async (req, res) => {
    const { actor, role } = actorFor(req, enabled());
    const key = idempotency.validateKey(req.get('Idempotency-Key'));
    const body = createBody(req.body);
    if (body.context) await verifyEvent(body.context.eventId);
    const client = await database.connect();
    let response, replay;
    try {
      await client.query('BEGIN');
      const hash = idempotency.hashBody(body);
      response = await idempotency.lookup(client, actor, 'ai-conversation-create', key, hash);
      replay = Boolean(response);
      if (replay) await requireOwner(client, response.id, actor);
      else {
        // An open conversation of this caller with the same context and no message yet is reused, so
        // remounts, "new conversation" taps and retries with a fresh key do not pile up empty ones.
        await client.query('SELECT pg_advisory_xact_lock(hashtextextended($1, 0))', [`ai-conversation-create:${actor}`]);
        const empty = await client.query(`SELECT * FROM conversations c WHERE c.type='AI_CHAT' AND c.ai_owner_id=$1
          AND c.ai_lifecycle='OPEN' AND c.ai_context IS NOT DISTINCT FROM $2::jsonb AND c.locale=$3
          AND NOT EXISTS (SELECT 1 FROM messages m WHERE m.conversation_id=c.id)
          ORDER BY c.created_at DESC LIMIT 1`, [actor, body.context ? JSON.stringify(body.context) : null, body.locale]);
        if (empty.rowCount) {
          await requireOwner(client, empty.rows[0].id, actor);
          response = projection(empty.rows[0]);
          replay = true;
          await idempotency.store(client, actor, 'ai-conversation-create', key, hash, response);
        }
      }
      if (!replay) {
        const id = randomUUID();
        const result = await client.query(`INSERT INTO conversations
          (id,type,context_type,context_id,stage,initiator_id,ai_owner_id,ai_lifecycle,ai_context,locale,version)
          VALUES ($1,'AI_CHAT','AI',$5,'AI',$2,$2,'OPEN',$3,$4,1) RETURNING *`, [id, actor, body.context ? JSON.stringify(body.context) : null, body.locale, id]);
        await client.query('INSERT INTO conversation_participants (conversation_id,user_id,role,display_name) VALUES ($1,$2,$3,$4)',
          [id, actor, role, String(req.auth.fullName || role).slice(0, 120)]);
        response = projection(result.rows[0]);
        await idempotency.store(client, actor, 'ai-conversation-create', key, hash, response);
      }
      await client.query('COMMIT');
    } catch (error) { await client.query('ROLLBACK'); throw error; } finally { client.release(); }
    res.status(replay ? 200 : 201).json(response);
  }));
  router.post('/ai/conversations/:id/archive', route(async (req, res) => {
    const { actor } = actorFor(req, enabled());
    const key = idempotency.validateKey(req.get('Idempotency-Key'));
    const body = archiveBody(req.body);
    const id = req.params.id;
    if (!uuid.test(id)) invalid();
    const operation = `ai-archive:${id.toLowerCase()}`;
    const client = await database.connect();
    let response, changed = false;
    try {
      await client.query('BEGIN');
      const hash = idempotency.hashBody(body);
      const conversation = await requireOwner(client, id, actor, true);
      const stored = await idempotency.lookup(client, actor, operation, key, hash);
      if (stored) response = stored;
      else {
        if (conversation.version !== body.expectedVersion) throw fail(409, 'VERSION_CONFLICT', 'Conversation version has changed');
        const active = await client.query("SELECT 1 FROM ai_turns WHERE conversation_id=$1 AND status IN ('QUEUED','RUNNING') LIMIT 1", [id]);
        if (active.rowCount) throw fail(409, 'AI_TURN_IN_PROGRESS', 'An AI turn is in progress');
        const updated = await client.query("UPDATE conversations SET ai_lifecycle='ARCHIVED', version=version+1, updated_at=NOW() WHERE id=$1 RETURNING *", [id]);
        response = projection(updated.rows[0]);
        await idempotency.store(client, actor, operation, key, hash, response);
        changed = true;
      }
      await client.query('COMMIT');
    } catch (error) { await client.query('ROLLBACK'); throw error; } finally { client.release(); }
    if (changed) Promise.resolve(emitUpdate(id, response)).catch(() => {});
    res.json(response);
  }));
  return router;
}
module.exports = { createRouter, createBody, archiveBody };
