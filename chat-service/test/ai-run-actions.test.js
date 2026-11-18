const test = require('node:test');
const assert = require('node:assert/strict');
const { registerRunActions } = require('../src/ai/runActions');
const express = require('express');

test('registers the public run endpoints', () => {
  const paths = [];
  const router = { get: path => paths.push(`GET ${path}`), post: path => paths.push(`POST ${path}`) };
  registerRunActions(router, { database: {}, enabled: () => true });
  assert.deepEqual(paths, ['GET /conversations/:id/ai-runs/:runId',
    'POST /conversations/:id/ai-runs/:runId/retry', 'POST /conversations/:id/ai-runs/:runId/cancel']);
});

test('retry creates one attempt, rejects a competing key, and replays', async t => {
  const cid = '11111111-1111-4111-8111-111111111111', rid = '22222222-2222-4222-8222-222222222222';
  const turn = { current_run_id: rid, source_message_id: '33333333-3333-4333-8333-333333333333', accepted_message_id: null };
  const run = { id: rid, turn_id: '44444444-4444-4444-8444-444444444444', attempt: 1, version: 2, execution_status: 'FAILED', delivery_status: 'SUPPRESSED', retryable: true };
  const keys = new Map(), outbox = [];
  let tail = Promise.resolve();
  const database = { async connect() {
    let release;
    return { release() {}, async query(sql, a = []) {
      if (sql === 'BEGIN') { const previous = tail; tail = new Promise(resolve => { release = resolve; }); await previous; return {}; }
      if (sql === 'COMMIT' || sql === 'ROLLBACK') { release(); return {}; }
      if (sql.startsWith('SELECT c.*')) return { rowCount: 1, rows: [{ ai_lifecycle: 'OPEN' }] };
      if (sql.startsWith('SELECT p.*')) return { rowCount: 1, rows: [{ ...run, ...turn }] };
      if (sql.startsWith('SELECT pg_advisory') || sql.startsWith('DELETE FROM chat_idempotency')) return {};
      if (sql.startsWith('SELECT request_hash')) { const row = keys.get(a[2]); return { rowCount: row ? 1 : 0, rows: row ? [row] : [] }; }
      if (sql.startsWith('INSERT INTO chat_idempotency')) { keys.set(a[2], { request_hash: a[3], response: JSON.parse(a[4]) }); return {}; }
      if (sql.startsWith('SELECT 1 FROM ai_turns')) return { rowCount: 0 };
      if (sql.startsWith('INSERT INTO ai_run_projections')) return { rows: [{ id: a[0], turn_id: a[1], attempt: a[2], retry_of_run_id: a[3], execution_status: 'QUEUED', delivery_status: 'PENDING', version: 1, deadline_at: new Date() }] };
      if (sql.startsWith('UPDATE ai_turns')) { turn.current_run_id = a[1]; return {}; }
      if (sql.startsWith('INSERT INTO ai_dispatch_outbox')) { outbox.push(a); return {}; }
      throw new Error(sql);
    } };
  } };
  const app = express(), router = express.Router(); app.use(express.json());
  app.use((req, _res, next) => { req.auth = { userId: 'owner' }; req.correlationId = 'test'; next(); });
  let quotaAllowed = false;
  registerRunActions(router, { database, enabled: () => true, quotaClient: { checkQuota: async () => quotaAllowed
    ? { allowed: true } : { allowed: false, code: 'AI_QUOTA_EXCEEDED', reason: 'DAILY', retryAfterSeconds: 60 } }, emit: () => {} });
  // Mounted where app.js mounts it, so Location is proven against the real public prefix.
  app.use('/api/v1/chat', router); app.use((err, _req, res, _next) => res.status(err.status || 500).json({ code: err.code }));
  const server = app.listen(0); t.after(() => server.close());
  async function retry(key) {
    const res = await fetch(`http://127.0.0.1:${server.address().port}/api/v1/chat/conversations/${cid}/ai-runs/${rid}/retry`, { method: 'POST', headers: { 'content-type': 'application/json', 'Idempotency-Key': key }, body: JSON.stringify({ expectedVersion: 2 }) });
    return { status: res.status, body: await res.json(), retryAfter: res.headers.get('retry-after'), location: res.headers.get('location') };
  }
  const denied = await retry('quota');
  assert.equal(denied.status, 429); assert.equal(denied.retryAfter, '60'); assert.equal(outbox.length, 0);
  assert.equal(denied.location, null);
  quotaAllowed = true;
  const [a, b] = await Promise.all([retry('a'), retry('b')]);
  const winner = a.status === 202 ? a : b;
  assert.equal(a.status === 202 ? b.status : a.status, 409);
  assert.equal(winner.body.attempt, 2); assert.equal(winner.body.retryOfRunId, rid);
  assert.equal(winner.body.turnId, run.turn_id);
  assert.equal(outbox.length, 1); assert.equal(outbox[0][2], `chat-run:${winner.body.id}`);
  // API §1: 202 + Location = relative public GET of the new run (host-free, so it survives any proxy/domain).
  assert.equal(winner.location, `/api/v1/chat/conversations/${cid}/ai-runs/${winner.body.id}`);
  const replay = await retry(a.status === 202 ? 'a' : 'b');
  assert.deepEqual(replay.body, winner.body);
  assert.equal(replay.status, 202); assert.equal(replay.location, winner.location);
});

test('cancel suppresses the run, replays, and refuses retry', async t => {
  const id = '11111111-1111-4111-8111-111111111111', runId = '22222222-2222-4222-8222-222222222222';
  const run = { id: runId, turn_id: id, current_run_id: runId, attempt: 1, execution_status: 'RUNNING', delivery_status: 'PENDING', version: 1 };
  const keys = new Map(), events = [];
  const client = { release() {}, async query(sql, a = []) {
    if (sql === 'BEGIN' || sql === 'ROLLBACK' || sql.startsWith('SELECT pg_advisory') || sql.startsWith('DELETE FROM chat_idempotency')) return {};
    if (sql === 'COMMIT') { events.push('commit'); return {}; }
    if (sql.startsWith('SELECT c.*')) return { rowCount: a[1] === 'owner' ? 1 : 0, rows: [{}] };
    if (sql.startsWith('SELECT p.*')) return { rowCount: 1, rows: [{ ...run }] };
    if (sql.startsWith('SELECT request_hash')) { const row = keys.get(a[1] + a[2]); return { rowCount: row ? 1 : 0, rows: row ? [row] : [] }; }
    if (sql.startsWith('INSERT INTO chat_idempotency')) { keys.set(a[1] + a[2], { request_hash: a[3], response: JSON.parse(a[4]) }); return {}; }
    if (sql.startsWith('UPDATE ai_run_projections')) { Object.assign(run, { execution_status: 'CANCELLED', delivery_status: 'SUPPRESSED', error_code: 'AI_CANCELLED', retryable: false, version: 2 }); return { rows: [run] }; }
    if (sql.startsWith('UPDATE ai_turns') || sql.startsWith('INSERT INTO ai_dispatch_outbox')) return {};
    throw new Error(sql);
  } };
  const app = express(), router = express.Router(); app.use(express.json());
  app.use((req, _res, next) => { req.auth = { userId: req.get('test-user') || 'owner' }; next(); });
  let enabled = false;
  registerRunActions(router, { database: { connect: async () => client }, enabled: () => enabled, emit: () => events.push('emit') }); app.use(router);
  app.use((error, _req, res, _next) => res.status(error.status || 500).json({ code: error.code }));
  const server = app.listen(0); t.after(() => server.close());
  async function post(action, key, version, user = 'owner') {
    const res = await fetch(`http://127.0.0.1:${server.address().port}/conversations/${id}/ai-runs/${runId}/${action}`, { method: 'POST', headers: { 'content-type': 'application/json', 'Idempotency-Key': key, 'test-user': user }, body: JSON.stringify({ expectedVersion: version }) });
    return { status: res.status, body: await res.json() };
  }
  assert.equal((await post('cancel', 'stale', 2)).body.code, 'VERSION_CONFLICT');
  const cancelled = await post('cancel', 'key', 1);
  assert.equal(cancelled.body.status, 'CANCELLED'); assert.equal(cancelled.body.deliveryStatus, 'SUPPRESSED');
  assert.deepEqual((await post('cancel', 'key', 1)).body, cancelled.body);
  assert.equal((await post('cancel', 'key', 2)).body.code, 'IDEMPOTENCY_CONFLICT');
  assert.equal((await post('retry', 'retry-disabled', 2)).status, 503);
  enabled = true;
  assert.equal((await post('retry', 'retry', 2)).status, 409);
  assert.equal((await post('cancel', 'terminal', 2)).body.status, 'CANCELLED');
  assert.equal((await post('cancel', 'other', 2, 'other')).status, 404);
  run.accepted_message_id = id;
  assert.equal((await post('cancel', 'committed', 2)).body.code, 'AI_RESULT_ALREADY_COMMITTED');
  assert.ok(events.indexOf('emit') > events.indexOf('commit'));
});

test('GET scopes a run to its owner and conversation without exposing other data', async t => {
  const id = '11111111-1111-4111-8111-111111111111', runId = '22222222-2222-4222-8222-222222222222';
  const other = '33333333-3333-4333-8333-333333333333';
  const database = { async query(sql, args) {
    if (sql.startsWith('SELECT c.*')) return { rowCount: args[1] === 'owner' ? 1 : 0, rows: [{}] };
    if (sql.startsWith('SELECT p.*')) return args[0] === runId && args[1] === id
      ? { rowCount: 1, rows: [{ id: runId, turn_id: other, attempt: 1, execution_status: 'FAILED', delivery_status: 'SUPPRESSED', version: 2, trace: 'secret' }] }
      : { rowCount: 0, rows: [] };
    throw new Error(sql);
  } };
  const app = express(), router = express.Router();
  app.use((req, _res, next) => { req.auth = { userId: req.get('test-user') || 'owner' }; next(); });
  registerRunActions(router, { database, enabled: () => true }); app.use(router);
  app.use((error, _req, res, _next) => res.status(error.status || 500).json({ code: error.code }));
  const server = app.listen(0); t.after(() => server.close());
  async function get(conversation, user) {
    const response = await fetch(`http://127.0.0.1:${server.address().port}/conversations/${conversation}/ai-runs/${runId}`, { headers: { 'test-user': user } });
    return { status: response.status, body: await response.json() };
  }
  const result = await get(id, 'owner');
  assert.equal(result.status, 200); assert.equal(result.body.id, runId); assert.equal(result.body.trace, undefined);
  assert.deepEqual(await get(id, 'other'), { status: 404, body: { code: 'RESOURCE_NOT_FOUND' } });
  assert.deepEqual(await get(other, 'owner'), { status: 404, body: { code: 'RESOURCE_NOT_FOUND' } });
});
