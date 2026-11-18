const test = require('node:test');
const assert = require('node:assert/strict');
const { createReconciler } = require('../src/ai/reconciler');

function fixture({ state, deadline = 100000, status = 'QUEUED', network = false, current = 'run' } = {}) {
  const row = { id: 'run', turn_id: 'turn', conversation_id: 'conversation', current_run_id: current,
    deadline_at: new Date(deadline), execution_status: status, delivery_status: 'PENDING',
    attempt: 1, version: 1, executed_version: 1 };
  const calls = [], events = [], requests = [];
  let inTransaction = false;
  const client = { release() {}, async query(sql, args = []) {
    calls.push({ sql, args });
    if (sql === 'BEGIN') inTransaction = true;
    if (sql === 'COMMIT' || sql === 'ROLLBACK') inTransaction = false;
    if (sql.includes('FOR UPDATE OF t,p')) return { rows: [{ ...row }], rowCount: 1 };
    if (sql.includes('UPDATE ai_run_projections')) {
      if (sql.includes("'EXPIRED'")) Object.assign(row, { execution_status: 'EXPIRED', delivery_status: 'SUPPRESSED', error_code: 'AI_TIMEOUT', retryable: true });
      else Object.assign(row, { execution_status: 'RUNNING', executed_version: args[1] });
      row.version++;
      return { rows: [{ ...row }], rowCount: 1 };
    }
    return { rows: [], rowCount: 1 };
  } };
  const db = { connect: async () => client, async query(sql, args) {
    calls.push({ sql, args });
    return { rows: sql.includes('SELECT p.id') ? [{ id: row.id, deadline_at: row.deadline_at }] : [] };
  } };
  const reconciler = createReconciler({ db, baseUrl: 'http://ai', now: Date.now,
    token: async audience => { assert.equal(audience, 'ai-service'); return 'jwt'; },
    fetchImpl: async (url, options) => {
      assert.equal(inTransaction, false); requests.push({ url: String(url), ...options });
      if (network) throw new Error('unavailable');
      return { ok: true, json: async () => ({ runId: 'run', ...state }) };
    },
    emit: async (...args) => { assert.equal(inTransaction, false); events.push(args); } });
  return { reconciler, row, calls, events, requests };
}

test('deadline expires even when AI is unavailable and emits after commit', async t => {
  t.mock.timers.enable({ apis: ['Date'], now: 110001 });
  const f = fixture({ network: true });
  await f.reconciler.sweep();
  assert.equal(f.events[0][1], 'ai:status');
  assert.equal(f.events[0][2].status, 'EXPIRED');
  assert.equal(f.events[0][2].deliveryStatus, 'SUPPRESSED');
  assert.equal(f.events[0][2].errorCode, 'AI_TIMEOUT');
  assert.equal(f.events[0][2].retryable, true);
  assert.match(f.calls.find(c => c.sql.includes('FOR UPDATE OF t,p')).sql, /FOR UPDATE OF t,p/);
  assert.match(f.calls[0].sql, /kind='ACK' AND status='FAILED'/);
  assert.match(f.calls[0].sql, /INTERVAL '7 days'/);
});

test('lost progress is recovered using the service JWT and version guard', async t => {
  t.mock.timers.enable({ apis: ['Date'], now: 90000 });
  const f = fixture({ state: { executionStatus: 'RUNNING', executionVersion: 2 } });
  await f.reconciler.sweep();
  assert.equal(f.row.execution_status, 'RUNNING');
  assert.equal(f.row.executed_version, 2);
  assert.equal(f.events[0][2].status, 'RUNNING');
  assert.equal(f.requests[0].url, 'http://ai/internal/v1/runs/run');
  assert.equal(f.requests[0].headers.Authorization, 'Bearer jwt');
  assert.equal(f.requests[0].method, 'GET');
});

test('terminal GET never commits a message and waits for callback before deadline', async t => {
  t.mock.timers.enable({ apis: ['Date'], now: 90000 });
  const f = fixture({ state: { executionStatus: 'SUCCEEDED', executionVersion: 3, deliveryStatus: 'PENDING', answer: 'ignored' } });
  await f.reconciler.sweep();
  assert.equal(f.events.length, 0);
  assert.equal(f.row.execution_status, 'QUEUED');
  assert.ok(!f.calls.some(c => /INSERT INTO messages|INSERT INTO ai_dispatch_outbox/i.test(c.sql)));
});

test('terminal or superseded projection is immutable across a race and repeated sweeps', async t => {
  t.mock.timers.enable({ apis: ['Date'], now: 110001 });
  for (const options of [{ status: 'SUCCEEDED' }, { current: 'new-run' }]) {
    const f = fixture(options);
    await f.reconciler.sweep(); await f.reconciler.sweep();
    assert.equal(f.events.length, 0);
    assert.ok(!f.calls.some(c => c.sql.includes('UPDATE ai_run_projections')));
  }
});
