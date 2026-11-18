const assert = require('node:assert/strict');
const http = require('node:http');
const test = require('node:test');
const express = require('express');
const { generateKeyPair, exportJWK, SignJWT } = require('jose');

const runId = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa';
const sourceMessageId = 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb';
const conversationId = 'cccccccc-cccc-cccc-cccc-cccccccccccc';
const body = { runId, sourceMessageId, maxMessages: 20, maxInputTokens: 12000 };

test('context endpoint checks service identity, binding, access and budget', async t => {
  const { privateKey, publicKey } = await generateKeyPair('RS256');
  const key = { ...await exportJWK(publicKey), kid: 'context-test', alg: 'RS256', use: 'sig' };
  const jwks = http.createServer((_req, res) => res.end(JSON.stringify({ keys: [key] })));
  await new Promise(resolve => jwks.listen(0, '127.0.0.1', resolve));
  t.after(() => jwks.close());
  process.env.AUTH_JWKS_URI = `http://127.0.0.1:${jwks.address().port}/jwks`;
  process.env.AUTH_ISSUER = 'context-test-issuer';
  const { createInternalRouter } = require('../src/ai/internalRoutes');
  let row = { execution_status: 'RUNNING', turn_status: 'RUNNING', deadline_at: new Date(Date.now() + 60000),
    current_run_id: runId, source_message_id: sourceMessageId, conversation_id: conversationId, type: 'AI_CHAT',
    ai_owner_id: 'owner', active_participant: true, dispatch_body: { authorizationMode: 'PUBLIC_RAG', contextRefs: [] } };
  let access = { allowed: true, checkedAt: '2026-11-17T10:00:00Z' };
  let accessCalls = 0, messageQueries = 0;
  const database = { query: async (sql, args) => {
    if (sql.includes('FROM ai_run_projections')) return { rowCount: row ? 1 : 0, rows: row ? [row] : [] };
    messageQueries++;
    assert.deepEqual(args, [conversationId, sourceMessageId, 'owner', 20]);
    assert.match(sql, /content_status.*REDACTED/s);
    assert.match(sql, /m\.conversation_id=\$1/);
    return { rows: [{ id: sourceMessageId, sender_role: 'ATTENDEE', body: 'hello' },
      { id: runId, sender_role: 'AI_ASSISTANT', body: 'older' }] };
  } };
  const app = express();
  app.use(express.json());
  app.use('/internal/v1', createInternalRouter({ database, checkAccess: async id => {
    assert.equal(id, 'owner'); accessCalls++; if (access instanceof Error) throw access; return access;
  } }));
  app.use((error, req, res, _next) => res.status(error.status || 500).json({ code: error.code, message: error.message, correlationId: req.correlationId, details: [] }));
  const server = http.createServer(app);
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => server.close());
  const token = claims => new SignJWT({ typ: 'service', sub: 'ai-service', aud: 'chat-service', scope: 'ai:context:read', ...claims })
    .setProtectedHeader({ alg: 'RS256', kid: 'context-test' }).setIssuer('context-test-issuer').setExpirationTime('5m').sign(privateKey);
  const request = async (payload = body, claims = {}) => fetch(`http://127.0.0.1:${server.address().port}/internal/v1/ai-context`, {
    method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${await token(claims)}` }, body: JSON.stringify(payload)
  });
  let response = await request();
  assert.equal(response.status, 200);
  assert.deepEqual(await response.json(), { conversationId, contextRevision: sourceMessageId,
    messages: [{ id: runId, role: 'assistant', body: 'older' }, { id: sourceMessageId, role: 'user', body: 'hello' }],
    contextRefs: [], accessVersion: 'public_rag:2026-11-17T10:00:00Z' });
  access = { allowed: true, checkedAt: 'later' };
  response = await request({ ...body, maxInputTokens: 13 });
  const limited = await response.json();
  assert.deepEqual(limited.messages, [{ id: sourceMessageId, role: 'user', body: 'hello' }]);
  assert.equal(limited.accessVersion, 'public_rag:later');
  assert.equal(accessCalls, 2);
  assert.equal((await request(body, { typ: 'access' })).status, 401);
  assert.equal((await request(body, { aud: 'wrong' })).status, 401);
  assert.equal((await request(body, { sub: 'other' })).status, 403);
  assert.equal((await request(body, { scope: '' })).status, 403);
  assert.equal((await request({ ...body, requesterRef: 'owner' })).status, 422);
  assert.equal((await request({ ...body, maxMessages: 21 })).status, 422);
  const original = row;
  row = null; assert.equal((await request()).status, 404);
  for (const changes of [{ current_run_id: sourceMessageId }, { execution_status: 'FAILED' },
    { turn_status: 'SUCCEEDED' }, { deadline_at: new Date(0) }, { source_message_id: runId }]) {
    row = { ...original, ...changes }; assert.equal((await request()).status, 409);
  }
  for (const changes of [{ active_participant: false }, { type: 'HUMAN_CHAT' },
    { dispatch_body: { authorizationMode: 'DELEGATED', contextRefs: [] } }]) {
    row = { ...original, ...changes }; assert.equal((await request()).status, 403);
  }
  row = original;
  const before = messageQueries;
  for (const denied of [false, { allowed: false }, { allowed: true }, new Error('timeout')]) {
    access = denied; assert.equal((await request()).status, 403);
  }
  assert.equal(messageQueries, before);
});

// Real Postgres (disposable schema in chat_db), same setup as rest.integration.test.js.
test('context sends only answered questions plus the current one: an unanswered ask must not reach the model again',
  { skip: !process.env.CHAT_DB_PASSWORD && 'needs CHAT_DB_PASSWORD (real chat_db)' }, async t => {
    const path = require('node:path');
    const { randomUUID } = require('node:crypto');
    const { Client } = require('pg');
    const { runner } = require('node-pg-migrate');
    const { getContext } = require('../src/ai/context');
    const schema = `chat_test_${randomUUID().replace(/-/g, '')}`;
    const dbConfig = { host: process.env.CHAT_DB_HOST || '127.0.0.1', port: Number(process.env.CHAT_DB_PORT || 55432),
      database: process.env.CHAT_DB_NAME || 'chat_db', user: process.env.CHAT_DB_USER || 'chat_owner',
      password: process.env.CHAT_DB_PASSWORD, connectionTimeoutMillis: 3000 };
    const db = new Client({ ...dbConfig, options: `-c search_path=${schema}` });
    await db.connect();
    t.after(async () => { await db.query(`DROP SCHEMA IF EXISTS "${schema}" CASCADE`); await db.end(); });
    await db.query(`CREATE SCHEMA "${schema}"`);
    await runner({ databaseUrl: dbConfig, dir: path.resolve(__dirname, '../migrations'), direction: 'up',
      migrationsTable: 'pgmigrations', schema, migrationsSchema: schema, count: Infinity,
      logger: { info() {}, warn() {}, error() {} } });

    const owner = 'owner-1', conv = randomUUID(), runId = randomUUID();
    await db.query(`INSERT INTO conversations (id,type,context_type,context_id,stage,initiator_id,ai_owner_id,ai_lifecycle,version)
      VALUES ($1,'AI_CHAT','AI',$3,'AI',$2,$2,'OPEN',1)`, [conv, owner, conv]);
    await db.query(`INSERT INTO conversation_participants (conversation_id,user_id,role,display_name) VALUES ($1,$2,'ATTENDEE','A')`, [conv, owner]);
    let seq = 0;
    const message = async (role, body, turnId = null) => {
      const id = randomUUID(); seq++;
      await db.query(`INSERT INTO messages (id,conversation_id,seq,sender_id,sender_role,client_message_id,kind,body,accepted_answer_turn_id)
        VALUES ($1,$2,$3,$4,$5,$6,'TEXT',$7,$8)`, [id, conv, seq, role === 'AI_ASSISTANT' ? 'AI_ASSISTANT' : owner, role, `c-${seq}`, body, turnId]);
      return id;
    };
    const turn = async (sourceId, status, acceptedId = null, currentRun = null) => {
      const id = randomUUID();
      await db.query(`INSERT INTO ai_turns (id,conversation_id,source_message_id,status,accepted_message_id,current_run_id)
        VALUES ($1,$2,$3,$4,$5,$6)`, [id, conv, sourceId, status, acceptedId, currentRun]);
      return id;
    };
    const answered = await message('ATTENDEE', 'answered question');
    const answeredTurn = await turn(answered, 'SUCCEEDED');
    const answer = await message('AI_ASSISTANT', 'the answer', answeredTurn);
    await db.query('UPDATE ai_turns SET accepted_message_id=$1 WHERE id=$2', [answer, answeredTurn]);
    await turn(await message('ATTENDEE', 'write 700 words (failed)'), 'FAILED');
    await turn(await message('ATTENDEE', 'list 8 tips (cancelled)'), 'CANCELLED');
    const current = await message('ATTENDEE', 'one sentence about parking');
    const currentTurn = await turn(current, 'RUNNING', null, runId);
    await db.query(`INSERT INTO ai_run_projections (id,turn_id,attempt,execution_status,delivery_status,deadline_at)
      VALUES ($1,$2,1,'RUNNING','PENDING',NOW() + interval '1 minute')`, [runId, currentTurn]);
    await db.query(`INSERT INTO ai_dispatch_outbox (id,kind,run_id,idempotency_key,body,status)
      VALUES ($1,'DISPATCH',$2,$4,$3,'SENT')`, [randomUUID(), runId, JSON.stringify({ authorizationMode: 'PUBLIC_RAG', contextRefs: [] }), runId]);

    const context = await getContext(db, async () => ({ allowed: true, checkedAt: 'now' }),
      { runId, sourceMessageId: current, maxMessages: 20, maxInputTokens: 12000 });
    assert.deepEqual(context.messages.map(m => [m.role, m.body]),
      [['user', 'answered question'], ['assistant', 'the answer'], ['user', 'one sentence about parking']]);
  });
