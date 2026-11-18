const test = require('node:test');
const assert = require('node:assert/strict');
const { createDispatcher } = require('../src/ai/dispatcher');

function fixture(options = {}) {
  const row = { id: 'outbox', kind: 'DISPATCH', run_id: 'run', idempotency_key: 'ignored',
    body: { runId: 'run', authorizationMode: 'PUBLIC_RAG' }, deadline_at: new Date(100000),
    projection_version: 1, execution_status: 'QUEUED', current_run_id: 'run', attempts: 0, created_at: new Date(0), ...options.row };
  const calls = []; const requests = []; const events = []; let active = false;
  const client = { release() {}, async query(sql, args = []) {
    calls.push({ sql, args });
    if (sql === 'BEGIN') active = true;
    if (sql === 'COMMIT' || sql === 'ROLLBACK') active = false;
    if (sql.includes('SELECT o.*')) return { rowCount: 1, rows: [{ ...row }] };
    if (sql.includes('RETURNING attempts')) return { rows: [{ attempts: ++row.attempts }] };
    if (sql.includes('SELECT id FROM ai_dispatch_outbox')) return { rowCount: 1 };
    if (sql.includes('SET body=$3::jsonb')) { row.body = JSON.parse(args[2]); return { rowCount: 1 }; }
    if (sql.includes('RETURNING p.*, t.conversation_id')) return { rowCount: 1, rows: [{ id: row.run_id,
      turn_id: 'turn', conversation_id: 'conversation', attempt: 1, execution_status: args[2],
      delivery_status: 'SUPPRESSED', error_code: args[3], retryable: args[4], version: 2 }] };
    return { rowCount: 1, rows: [] };
  } };
  const dispatcher = createDispatcher({ db: { connect: async () => client }, baseUrl: 'http://ai',
    token: async audience => { assert.equal(audience, 'ai-service'); return 'service-jwt'; }, now: () => options.now || 0,
    random: () => 0.5, emit: async (...args) => { assert.equal(active, false); events.push(args); },
    fetchImpl: async (url, init) => { assert.equal(active, false); requests.push({ url: String(url), ...init });
      if (options.network) throw new Error('network');
      if (options.responses) return options.responses.shift();
      return { status: options.status || 202 }; } });
  return { dispatcher, calls, requests, events };
}

test('dispatch retries keep the same key and body and never hold a transaction over HTTP', async () => {
  const f = fixture({ status: 503 });
  await f.dispatcher.processOne(); await f.dispatcher.processOne();
  assert.deepEqual(f.requests.map(r => r.headers['Idempotency-Key']), ['chat-run:run', 'chat-run:run']);
  assert.equal(f.requests[0].body, f.requests[1].body);
  assert.equal(f.requests[0].headers.Authorization, 'Bearer service-jwt');
  assert.equal(f.requests[0].headers['X-Service-Token'], undefined);
  assert.deepEqual(f.calls.filter(c => c.sql.includes('next_attempt_at=CASE')).map(c => c.args[5]), [1000, 2000]);
  assert.match(f.calls.find(c => c.sql.includes('SELECT o.*')).sql, /FOR UPDATE OF o SKIP LOCKED/);
});

test('expired dispatch uses CAS and emits only after commit without sending', async () => {
  const f = fixture({ now: 100001 }); await f.dispatcher.processOne();
  assert.equal(f.requests.length, 0);
  assert.match(f.calls.find(c => c.sql.includes('RETURNING p.*,')).sql, /p.version=\$2/);
  assert.equal(f.events[0][2].status, 'EXPIRED');
  assert.equal(f.events[0][2].errorCode, 'AI_TIMEOUT');
  assert.equal(f.events[0][2].retryable, true);
});

test('conflict fails the projection and authentication failure stops the loop', async () => {
  const conflict = fixture({ status: 409 }); await conflict.dispatcher.processOne();
  assert.equal(conflict.events[0][2].status, 'FAILED');
  assert.equal(conflict.events[0][2].retryable, false);
  const auth = fixture({ status: 403 }); assert.equal(await auth.dispatcher.processOne(), 'auth');
  assert.equal(auth.calls.find(c => c.sql.includes('next_attempt_at=CASE')).args[3], 'AI_SERVICE_AUTH_FAILED');
});

test('cancel and ack use stored keys and bodies', async () => {
  for (const kind of ['CANCEL', 'ACK']) {
    const body = kind === 'CANCEL' ? { expectedVersion: 1, reason: 'USER' } : { resultEventId: 'event', deliveryStatus: 'SUPPRESSED' };
    const f = fixture({ row: { kind, idempotency_key: 'stored', body } }); await f.dispatcher.processOne();
    assert.equal(f.requests[0].url, `http://ai/internal/v1/runs/run/${kind.toLowerCase()}`);
    assert.equal(f.requests[0].headers['Idempotency-Key'], 'stored');
    assert.deepEqual(JSON.parse(f.requests[0].body), body);
  }
});

test('cancel refreshes the version on conflict and retains its key for retries', async () => {
  const f = fixture({ row: { kind: 'CANCEL', idempotency_key: 'stored', body: { expectedVersion: 1, reason: 'AI_CANCELLED' } },
    responses: [{ status: 409 }, { status: 200, json: async () => ({ executionVersion: 2 }) }, { status: 503 }, { status: 200 }] });
  await f.dispatcher.processOne(); await f.dispatcher.processOne();
  assert.deepEqual(f.requests.map(r => r.method), ['POST', 'GET', 'POST', 'POST']);
  assert.equal(f.requests[1].url, 'http://ai/internal/v1/runs/run');
  assert.deepEqual(f.requests.filter(r => r.method === 'POST').map(r => r.headers['Idempotency-Key']), ['stored', 'stored', 'stored']);
  assert.equal(JSON.parse(f.requests[2].body).expectedVersion, 2);
  assert.equal(f.requests[2].body, f.requests[3].body);
});

test('successful dispatch marks the projection without changing its status', async () => {
  const f = fixture(); await f.dispatcher.processOne();
  const marker = f.calls.find(c => c.sql.includes('dispatched_at=COALESCE'));
  assert.ok(marker); assert.doesNotMatch(marker.sql, /execution_status\s*=/);
  assert.equal(f.calls.find(c => c.sql.includes('next_attempt_at=CASE')).args[2], 'SENT');
});

test('network errors are retried without persisting exception text', async () => {
  const f = fixture({ network: true }); await f.dispatcher.processOne();
  const update = f.calls.find(c => c.sql.includes('next_attempt_at=CASE'));
  assert.equal(update.args[2], 'PENDING'); assert.equal(update.args[3], 'AI_PROVIDER_UNAVAILABLE');
});

test('permanent client errors terminate cancel, ack, and dispatch rows', async () => {
  for (const [kind, status] of [['CANCEL', 404], ['ACK', 422], ['DISPATCH', 400]]) {
    const f = fixture({ status, row: { kind } }); await f.dispatcher.processOne();
    const update = f.calls.find(c => c.sql.includes('next_attempt_at=CASE'));
    assert.equal(update.args[2], 'FAILED');
    assert.equal(update.args[3], 'AI_REQUEST_REJECTED');
    assert.equal(update.args[4], false);
  }
});

test('delivery stops at seven days and retry delay cannot extend the limit', async () => {
  const limit = 7 * 24 * 60 * 60 * 1000;
  const old = fixture({ now: limit, row: { kind: 'ACK' } });
  await old.dispatcher.processOne();
  assert.equal(old.requests.length, 0);
  const stopped = old.calls.find(c => c.sql.includes('next_attempt_at=CASE'));
  assert.equal(stopped.args[2], 'FAILED');
  assert.equal(stopped.args[3], 'AI_OUTBOX_EXPIRED');
  const near = fixture({ now: limit - 100, status: 503, row: { kind: 'ACK' } });
  await near.dispatcher.processOne();
  const retry = near.calls.find(c => c.sql.includes('next_attempt_at=CASE'));
  assert.equal(retry.args[2], 'PENDING');
  assert.equal(retry.args[5], 100);
});
