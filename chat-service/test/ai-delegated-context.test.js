const test = require('node:test');
const assert = require('node:assert/strict');
const http = require('node:http');
const express = require('express');
const { generateKeyPair, exportJWK, SignJWT } = require('jose');

test('delegated context requires a valid grant and current authorization', async t => {
  const { privateKey, publicKey } = await generateKeyPair('RS256');
  const jwks = http.createServer((_req, res) => res.end(JSON.stringify({ keys: [{ ...awaitKey, kid: 'grant', alg: 'RS256', use: 'sig' }] })));
  const awaitKey = await exportJWK(publicKey);
  await new Promise(resolve => jwks.listen(0, '127.0.0.1', resolve));
  t.after(() => jwks.close());
  process.env.AUTH_JWKS_URI = `http://127.0.0.1:${jwks.address().port}/jwks`;
  process.env.AUTH_ISSUER = 'grant-test';
  const { createInternalRouter } = require('../src/ai/internalRoutes');
  const runId = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa', sourceMessageId = 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb';
  const ref = 'cccccccc-cccc-cccc-cccc-cccccccccccc', owner = 'owner';
  const row = { execution_status: 'RUNNING', turn_status: 'RUNNING', deadline_at: new Date(Date.now() + 60000), current_run_id: runId,
    source_message_id: sourceMessageId, conversation_id: 'conversation', type: 'AI_CHAT', ai_owner_id: owner, active_participant: true,
    dispatch_body: { authorizationMode: 'DELEGATED', authorizationRef: ref, contextRefs: [] } };
  let version = null, decision = { active: true, subjectRef: owner, accessVersion: 7 };
  const database = { query: async (sql, args) => {
    if (sql.startsWith('UPDATE ai_run_projections')) {
      if (version && version !== args[1]) return { rowCount: 0 };
      version = args[1]; return { rowCount: 1 };
    }
    if (sql.includes('FROM ai_run_projections')) return { rowCount: 1, rows: [row] };
    return { rows: [{ id: sourceMessageId, sender_role: 'ATTENDEE', body: 'hello' }] };
  } };
  const app = express(); app.use(express.json());
  app.use('/internal/v1', createInternalRouter({ database, checkAccess: async () => ({ allowed: true, checkedAt: 'now' }),
    authorizationClient: { introspect: async () => { if (decision instanceof Error) throw decision; return decision; } } }));
  app.use((error, _req, res, _next) => res.status(error.status || 500).json({ code: error.code }));
  const server = http.createServer(app); await new Promise(resolve => server.listen(0, '127.0.0.1', resolve)); t.after(() => server.close());
  const sign = (claims, expiry = '5m') => new SignJWT(claims).setProtectedHeader({ alg: 'RS256', kid: 'grant' }).setIssuer('grant-test').setExpirationTime(expiry).sign(privateKey);
  const service = await sign({ typ: 'service', sub: 'ai-service', aud: 'chat-service', scope: 'ai:context:read' });
  const claims = { typ: 'delegated_access', aud: 'chat-service', act: 'ai-service', scopes: ['chat:context:read'], sub: owner, run_id: runId, authorization_ref: ref };
  const request = async grant => fetch(`http://127.0.0.1:${server.address().port}/internal/v1/ai-context`, { method: 'POST',
    headers: { Authorization: `Bearer ${service}`, 'Content-Type': 'application/json', ...(grant ? { 'X-AI-Execution-Grant': grant } : {}) },
    body: JSON.stringify({ runId, sourceMessageId, maxMessages: 20, maxInputTokens: 1000 }) });
  let response = await request(await sign(claims));
  assert.equal(response.status, 200); const data = await response.json();
  assert.equal(data.accessVersion, 'delegated:7'); assert.equal(data.messages[0].body, 'hello');
  for (const changes of [{ aud: 'other' }, { aud: ['chat-service', 'other'] }, { sub: 'other' }, { run_id: sourceMessageId },
    { authorization_ref: sourceMessageId }, { typ: 'access' }, { scopes: [] }, { act: 'other' }]) {
    assert.equal((await request(await sign({ ...claims, ...changes }))).status, 403);
  }
  assert.equal((await request(await sign(claims, '1s ago'))).status, 403);
  assert.equal((await request()).status, 403);
  for (const value of [{ active: false }, new Error('offline'), { active: true, subjectRef: owner, accessVersion: 8 }]) {
    decision = value; assert.equal((await request(await sign(claims))).status, 403);
  }
});
