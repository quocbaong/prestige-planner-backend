const express = require('express');
const { requireServiceJwt } = require('../middleware/serviceAuth');
const { getContext } = require('./context');
const { handleEvent } = require('./results');
const { fail } = require('./errors');
const { validateKey, hashBody } = require('./idempotency');

async function invalidate({ database, emit = require('../realtime/realtime').emitToAiOwner }, body, key) {
  validateKey(key);
  const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
  const fields = (x, keys) => x && typeof x === 'object' && !Array.isArray(x) && Object.keys(x).length === keys.length && keys.every(k => Object.hasOwn(x, k));
  if (!fields(body, ['schemaVersion', 'eventId', 'occurredAt', 'reason', 'refs']) || body.schemaVersion !== 1 || typeof body.eventId !== 'string' || !uuid.test(body.eventId) || body.eventId !== key || typeof body.occurredAt !== 'string' || !/^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?(?:Z|[+-]\d\d:\d\d)$/.test(body.occurredAt) || !Number.isFinite(Date.parse(body.occurredAt)) || !['WITHDRAWN', 'DELETED', 'SCOPE_REVOKED'].includes(body.reason) || !Array.isArray(body.refs) || !body.refs.length || body.refs.length > 100 || !body.refs.every(ref => fields(ref, ['owner', 'resourceType', 'resourceId']) && Object.values(ref).every(v => typeof v === 'string' && v.length > 0))) throw fail(422, 'AI_INPUT_INVALID', 'Invalid AI request');
  const client = await database.connect(), hash = hashBody(body);
  let response, changed = [];
  try {
    await client.query('BEGIN');
    await client.query('SELECT pg_advisory_xact_lock(hashtextextended($1, 0))', [`content-invalidation:${key}`]);
    const prior = await client.query("SELECT request_hash, response FROM chat_idempotency_keys WHERE actor='ai-service' AND operation='content-invalidation' AND key=$1", [key]);
    if (prior.rowCount) {
      if (prior.rows[0].request_hash !== hash) throw fail(409, 'IDEMPOTENCY_CONFLICT', 'Idempotency key already used with a different request');
      response = prior.rows[0].response;
    } else {
      const result = await client.query(`UPDATE messages m SET content_status='REDACTED' FROM conversations c WHERE c.id=m.conversation_id AND c.type='AI_CHAT' AND m.sender_role='AI_ASSISTANT' AND m.content_status IS DISTINCT FROM 'REDACTED' AND EXISTS (SELECT 1 FROM jsonb_array_elements($1::jsonb) ref WHERE m.content_access_refs @> jsonb_build_array(ref)) RETURNING m.id, m.conversation_id, m.seq`, [JSON.stringify(body.refs)]);
      changed = result.rows;
      await client.query(`UPDATE conversations c SET last_message_preview=NULL FROM messages m WHERE m.conversation_id=c.id AND m.id=ANY($1::uuid[]) AND c.last_message_seq=m.seq`, [changed.map(row => row.id)]);
      response = { accepted: true, redactedCount: changed.length };
      await client.query("INSERT INTO chat_idempotency_keys (actor,operation,key,request_hash,response,expires_at) VALUES ('ai-service','content-invalidation',$1,$2,$3::jsonb,NOW()+INTERVAL '7 days')", [key, hash, JSON.stringify(response)]);
    }
    await client.query('COMMIT');
  } catch (error) { await client.query('ROLLBACK'); throw error; } finally { client.release(); }
  for (const row of changed) Promise.resolve().then(() => emit(row.conversation_id, 'message:redacted', { conversationId: row.conversation_id, messageId: row.id, contentStatus: 'REDACTED' })).catch(() => {});
  return response;
}
function createInternalRouter({ database, checkAccess, checkContentAccess, emit, authorizationClient }) {
  const router = express.Router();
  router.post('/ai-context', requireServiceJwt({ audience: 'chat-service', allowedSubjects: ['ai-service'] }),
    (req, res, next) => {
      if (typeof req.auth.scope !== 'string' || !req.auth.scope.split(' ').includes('ai:context:read')) {
        return res.status(403).json({ code: 'FORBIDDEN', message: 'Service access denied', correlationId: req.correlationId, details: [] });
      }
      return Promise.resolve(getContext(database, checkAccess, req.body, checkContentAccess, req.get('X-AI-Execution-Grant'), authorizationClient)).then(result => res.json(result)).catch(next);
    });
  router.post('/content-invalidations', requireServiceJwt({ audience: 'chat-service', allowedSubjects: ['ai-service'] }),
    (req, res, next) => {
      if (typeof req.auth.scope !== 'string' || !req.auth.scope.split(' ').includes('chat:content-invalidate')) return res.status(403).json({ code: 'FORBIDDEN', message: 'Service access denied', correlationId: req.correlationId, details: [] });
      return Promise.resolve(invalidate({ database, emit }, req.body, req.get('Idempotency-Key'))).then(result => res.json(result)).catch(next);
    });
  for (const kind of ['progress', 'results']) router.post(`/ai-${kind}`,
    requireServiceJwt({ audience: 'chat-service', allowedSubjects: ['ai-service'] }),
    (req, res, next) => Promise.resolve(handleEvent({ database, checkAccess, checkContentAccess, emit, authorizationClient }, kind, req.body, req.get('Idempotency-Key')))
      .then(result => res.json(result)).catch(next));
  return router;
}
module.exports = { createInternalRouter, invalidate };
