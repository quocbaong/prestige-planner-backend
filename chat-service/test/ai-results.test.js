const test = require('node:test');
const assert = require('node:assert/strict');
const http = require('node:http');
const express = require('express');
const { generateKeyPair, exportJWK, SignJWT } = require('jose');
const { handleEvent } = require('../src/ai/results');

const runId = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa';
const turnId = 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb';
const sourceMessageId = 'cccccccc-cccc-cccc-cccc-cccccccccccc';
const eventId = 'dddddddd-dddd-dddd-dddd-dddddddddddd';
const success = { schemaVersion: 1, eventId, runId, turnId, attempt: 1, correlationId: 'c', sourceMessageId,
  status: 'SUCCEEDED', completedAt: '2026-11-17T00:00:00Z', version: 2, causationId: 'c',
  outcome: 'ANSWERED', answer: 'Hello', citations: [], cards: [], contentAccessRefs: [] };

function fixture(overrides = {}) {
  const state = { row: { id: runId, turn_id: turnId, attempt: 1, current_run_id: runId, source_message_id: sourceMessageId,
    conversation_id: 'conversation', ai_owner_id: 'owner', execution_status: 'RUNNING', version: 1,
    deadline_at: new Date(Date.now() + 60000), ...overrides }, events: new Map(), outbox: [], messages: [], emitted: [], committed: false };
  const client = { release() {}, async query(sql, args = []) {
    if (sql === 'BEGIN') { state.committed = false; return {}; }
    if (sql === 'COMMIT') { state.committed = true; return {}; }
    if (sql === 'ROLLBACK' || sql.includes('pg_advisory')) return {};
    if (sql.startsWith('SELECT kind')) { const value = state.events.get(args[0]); return { rowCount: value ? 1 : 0, rows: value ? [value] : [] }; }
    if (sql.includes('FROM ai_run_projections p')) return { rowCount: 1, rows: [state.row] };
    if (sql.startsWith('SELECT 1 FROM conversation_participants')) return { rowCount: 1, rows: [{}] };
    if (sql.startsWith('UPDATE conversations')) return { rows: [{ last_message_seq: '1' }] };
    if (sql.includes('INSERT INTO messages')) {
      assert.match(sql, /VALUES\s*\(\$1,\$2,\$3,'AI_ASSISTANT','AI_ASSISTANT',\$8,/);
      assert.equal(args[7], args[0]);
      if (state.existing) return { rowCount: 0, rows: [] };
      const message = { id: args[0], seq: '1', body: args[3], payload: JSON.parse(args[4]), refs: JSON.parse(args[5]) }; state.messages.push(message); return { rowCount: 1, rows: [message] };
    }
    if (sql.startsWith('SELECT id FROM messages')) return { rows: [{ id: state.existing }] };
    if (sql.includes("SET execution_status='RUNNING'")) {
      state.row = { ...state.row, execution_status: 'RUNNING', executed_version: args[1], version: state.row.version + 1 };
      return { rows: [state.row] };
    }
    if (sql.startsWith('UPDATE ai_run_projections')) {
      state.row = { ...state.row, execution_status: args[1], delivery_status: args[2], error_code: args[3], retryable: args[4], message_id: args[5], version: state.row.version + 1 };
      return { rows: [state.row] };
    }
    if (sql.startsWith('UPDATE ai_turns')) return {};
    if (sql.includes('INSERT INTO ai_dispatch_outbox')) { state.outbox.push(JSON.parse(args[3])); return {}; }
    if (sql.includes('INSERT INTO ai_inbound_events')) { state.events.set(args[0], { kind: args[1], request_hash: args[3], response: JSON.parse(args[4]) }); return {}; }
    throw new Error(`Unexpected query: ${sql}`);
  } };
  const deps = { database: { connect: async () => client }, checkAccess: async () => ({ allowed: true, checkedAt: 'now' }),
    emit: async (...args) => { assert.equal(state.committed, true); state.emitted.push(args); } };
  return { state, deps };
}

test('result replay is stable and differing payload conflicts', async () => {
  const { state, deps } = fixture();
  const first = await handleEvent(deps, 'results', success, eventId);
  assert.deepEqual(await handleEvent(deps, 'results', success, eventId), first);
  await assert.rejects(handleEvent(deps, 'results', { ...success, answer: 'changed' }, eventId), { status: 409, code: 'IDEMPOTENCY_CONFLICT' });
  assert.equal(state.messages.length, 1); assert.equal(state.outbox.length, 1);
  assert.equal(state.outbox[0].deliveryStatus, 'COMMITTED');
});
test('access is checked before the transaction begins', async () => {
  const { deps } = fixture();
  const client = await deps.database.connect();
  const query = client.query;
  let checked = false;
  client.query = async (sql, args) => {
    if (sql === 'BEGIN') assert.equal(checked, true);
    return query(sql, args);
  };
  deps.checkAccess = async owner => { assert.equal(owner, 'owner'); checked = true; return { allowed: true, checkedAt: 'now' }; };
  await handleEvent(deps, 'results', success, eventId);
  assert.equal(checked, true);
});
test('cancelled, expired, old and unauthorized results are suppressed', async () => {
  for (const row of [{ execution_status: 'CANCELLED' }, { deadline_at: new Date(0) }, { current_run_id: sourceMessageId }, {}]) {
    const { state, deps } = fixture(row);
    if (!Object.keys(row).length) deps.checkAccess = async () => false;
    const result = await handleEvent(deps, 'results', success, eventId);
    assert.equal(result.deliveryStatus, 'SUPPRESSED'); assert.equal(state.messages.length, 0);
    assert.equal(state.outbox[0].deliveryStatus, 'SUPPRESSED');
    assert.deepEqual(await handleEvent(deps, 'results', success, eventId), result);
  }
});
test('failure is visible in projection but its ACK is suppressed', async () => {
  const { state, deps } = fixture();
  const { answer, outcome, citations, cards, contentAccessRefs, ...base } = success;
  const result = await handleEvent(deps, 'results', { ...base, status: 'FAILED', errorCode: 'AI_PROVIDER_UNAVAILABLE', retryable: true }, eventId);
  assert.equal(result.deliveryStatus, 'FAILED'); assert.equal(state.row.delivery_status, 'FAILED');
  assert.equal(state.outbox[0].deliveryStatus, 'SUPPRESSED');
});
test('accepted answer uniqueness returns the existing message', async () => {
  const { state, deps } = fixture(); state.existing = sourceMessageId;
  const result = await handleEvent(deps, 'results', success, eventId);
  assert.equal(result.messageId, sourceMessageId); assert.equal(state.messages.length, 0);
});
test('progress ignores stale versions and terminal runs', async () => {
  const { state, deps } = fixture({ executed_version: 3 });
  const progress = { schemaVersion: 1, eventId, runId, turnId, attempt: 1, correlationId: 'c',
    executionStatus: 'RUNNING', executionVersion: 3, occurredAt: '2026-11-17T00:00:00Z' };
  assert.equal((await handleEvent(deps, 'progress', progress, eventId)).accepted, false);
  const nextId = 'eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee';
  const next = { ...progress, eventId: nextId, executionVersion: 4 };
  assert.equal((await handleEvent(deps, 'progress', next, nextId)).accepted, true);
  state.row.execution_status = 'CANCELLED';
  const lastId = 'ffffffff-ffff-ffff-ffff-ffffffffffff';
  assert.equal((await handleEvent(deps, 'progress', { ...next, eventId: lastId, executionVersion: 5 }, lastId)).accepted, false);
});
test('internal callback requires the AI service JWT', async t => {
  const { privateKey, publicKey } = await generateKeyPair('RS256');
  const key = { ...await exportJWK(publicKey), kid: 'results-test', alg: 'RS256', use: 'sig' };
  const jwks = http.createServer((_req, res) => res.end(JSON.stringify({ keys: [key] })));
  await new Promise(resolve => jwks.listen(0, '127.0.0.1', resolve));
  t.after(() => jwks.close());
  process.env.AUTH_JWKS_URI = `http://127.0.0.1:${jwks.address().port}/jwks`;
  process.env.AUTH_ISSUER = 'results-test-issuer';
  const { createInternalRouter } = require('../src/ai/internalRoutes');
  const { deps } = fixture();
  const app = express(); app.use(express.json()); app.use('/internal/v1', createInternalRouter(deps));
  app.use((error, _req, res, _next) => res.status(error.status || 500).json({ code: error.code }));
  const server = http.createServer(app);
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => server.close());
  const request = async claims => {
    const token = await new SignJWT({ typ: 'service', sub: 'ai-service', aud: 'chat-service', ...claims })
      .setProtectedHeader({ alg: 'RS256', kid: 'results-test' }).setIssuer('results-test-issuer').setExpirationTime('5m').sign(privateKey);
    return fetch(`http://127.0.0.1:${server.address().port}/internal/v1/ai-results`, { method: 'POST',
      headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json', 'Idempotency-Key': eventId }, body: JSON.stringify(success) });
  };
  assert.equal((await request({ typ: 'access' })).status, 401);
  assert.equal((await request({ aud: 'other' })).status, 401);
  assert.equal((await request({ sub: 'other' })).status, 403);
  assert.equal((await request({})).status, 200);
  const invalidation = async claims => {
    const token = await new SignJWT({ typ: 'service', sub: 'ai-service', aud: 'chat-service', ...claims })
      .setProtectedHeader({ alg: 'RS256', kid: 'results-test' }).setIssuer('results-test-issuer').setExpirationTime('5m').sign(privateKey);
    return fetch(`http://127.0.0.1:${server.address().port}/internal/v1/content-invalidations`, { method: 'POST', headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' }, body: '{}' });
  };
  assert.equal((await invalidation({ typ: 'access', scope: 'chat:content-invalidate' })).status, 401);
  assert.equal((await invalidation({ sub: 'other', scope: 'chat:content-invalidate' })).status, 403);
  assert.equal((await invalidation({ scope: 'wrong' })).status, 403);

});

test('result suppresses withdrawn and unverified sources before commit', async () => {
  const ref = { owner: 'ai-service', resourceType: 'DOCUMENT', resourceId: 'doc', revision: '1', accessScope: 'PUBLIC' };
  for (const mode of ['withdrawn', 'unreachable']) {
    const { state, deps } = fixture();
    let checked = false;
    deps.checkContentAccess = async refs => { checked = true; if (mode === 'unreachable') throw Error('offline'); return refs.map(ref => ({ ref, available: false, reasonCode: 'WITHDRAWN' })); };
    const client = await deps.database.connect(), query = client.query;
    client.query = async (sql, args) => { if (sql === 'BEGIN') assert.equal(checked, true); return query(sql, args); };
    const result = await handleEvent(deps, 'results', { ...success, contentAccessRefs: [ref] }, eventId);
    assert.equal(result.deliveryStatus, 'SUPPRESSED'); assert.equal(result.reasonCode, 'AI_CONTEXT_REVOKED'); assert.equal(state.messages.length, 0);
  }
});

test('delegated result is suppressed when authorization is revoked or changed', async () => {
  for (const decision of [{ active: false }, { active: true, subjectRef: 'owner', accessVersion: 2 }, new Error('offline')]) {
    const { state, deps } = fixture({ authorization_mode: 'DELEGATED', authorization_ref: 'ref', access_version: 'delegated:1',
      dispatch_body: { authorizationMode: 'DELEGATED', authorizationRef: 'ref' } });
    deps.authorizationClient = { introspect: async () => { if (decision instanceof Error) throw decision; return decision; }, revoke: async () => {} };
    const result = await handleEvent(deps, 'results', success, eventId);
    assert.equal(result.deliveryStatus, 'SUPPRESSED'); assert.equal(result.reasonCode, 'AI_CONTEXT_REVOKED');
    assert.equal(state.row.error_code, 'AI_CONTEXT_REVOKED'); assert.equal(state.messages.length, 0);
  }
});

test('invalid card routes are rejected before storage', async () => {
  const { state, deps } = fixture();
  const card = { type: 'EVENT', resourceId: 'event-1', title: 'Event', status: 'PUBLISHED', asOf: '2026-11-25T10:00:00Z', routeKey: 'EVIL', routeParams: { eventId: 'event-1' } };
  await assert.rejects(handleEvent(deps, 'results', { ...success, cards: [card] }, eventId), { status: 422, code: 'AI_INPUT_INVALID' });
  assert.equal(state.messages.length, 0);
});

test('valid delegated cards and owner references are stored', async () => {
  const { state, deps } = fixture({ authorization_mode: 'DELEGATED', authorization_ref: 'ref', access_version: 'delegated:1',
    dispatch_body: { authorizationMode: 'DELEGATED', authorizationRef: 'ref' } });
  deps.authorizationClient = { introspect: async () => ({ active: true, subjectRef: 'owner', accessVersion: 1 }), revoke: async () => {} };
  deps.checkContentAccess = async refs => refs.map(ref => ({ ref, available: true }));
  const card = { type: 'ORDER', resourceId: 'order-1', title: 'Order', status: 'CONFIRMED', asOf: '2026-11-25T10:00:00Z', routeKey: 'ORDER_DETAILS', routeParams: { registrationId: 'order-1' } };
  const ref = { owner: 'order-service', resourceType: 'ORDER', resourceId: 'order-1', revision: '1', accessScope: 'OWNER' };
  const result = await handleEvent(deps, 'results', { ...success, cards: [card], contentAccessRefs: [ref] }, eventId);
  assert.equal(result.deliveryStatus, 'COMMITTED');
  assert.deepEqual(state.messages[0].payload.cards, [card]); assert.deepEqual(state.messages[0].refs, [ref]);
});
