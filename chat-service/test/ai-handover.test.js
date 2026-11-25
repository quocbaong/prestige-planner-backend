const test = require('node:test');
const assert = require('node:assert/strict');
const express = require('express');
const { createRouter } = require('../src/ai/handover');

const source = '11111111-1111-4111-8111-111111111111';
const event = '22222222-2222-4222-8222-222222222222';
const target = '33333333-3333-4333-8333-333333333333';
const message = '44444444-4444-4444-8444-444444444444';
const valid = { eventId: event, topic: 'OTHER', summary: 'Help please', shareSummary: true };

async function fixture(t) {
  const state = { rows: new Map(), sends: [], creates: 0, history: ['original'] };
  const client = { release() {}, async query(sql, a = []) {
    if (sql.startsWith('SELECT pg_advisory')) return {};
    if (sql.startsWith('SELECT * FROM ai_handover_operations')) {
      const row = state.rows.get(a[1]); return { rows: row ? [row] : [], rowCount: row ? 1 : 0 };
    }
    if (sql.startsWith('INSERT INTO ai_handover_operations')) {
      const row = { id: a[0], caller_id: a[1], idempotency_key: a[2], request_hash: a[3], source_conversation_id: a[4], event_id: a[5], topic: a[6], client_message_id: a[7], status: 'PENDING', target_conversation_id: null, target_message_id: null, error_code: null, version: 1 };
      state.rows.set(a[2], row); return { rows: [row] };
    }
    if (sql.startsWith('UPDATE ai_handover_operations')) {
      const row = [...state.rows.values()].find(r => r.id === a[0]);
      if (sql.includes("status='CONVERSATION_CREATED'")) Object.assign(row, { target_conversation_id: a[1], status: 'CONVERSATION_CREATED' });
      if (sql.includes("status='DELIVERED'")) Object.assign(row, { target_message_id: a[1], status: 'DELIVERED' });
      if (sql.includes("status='FAILED'")) Object.assign(row, { status: 'FAILED', error_code: a[1] });
      row.version++; return { rows: [row] };
    }
    throw new Error(sql);
  } };
  const database = { connect: async () => client, async query(sql, a) {
    if (sql.startsWith('SELECT p.role')) return { rowCount: a[1] === 'owner' ? 1 : 0, rows: [{ role: 'ATTENDEE' }] };
    if (sql.startsWith('SELECT * FROM ai_handover_operations')) {
      const row = [...state.rows.values()].find(r => r.id === a[0] && r.source_conversation_id === a[1] && r.caller_id === a[2]);
      return { rowCount: row ? 1 : 0, rows: row ? [row] : [] };
    }
    throw new Error(sql);
  } };
  const app = express(); app.use(express.json());
  app.use((req, _res, next) => { req.auth = { userId: req.get('test-user') || 'owner', role: req.get('test-role') || 'ATTENDEE' }; next(); });
  app.use(createRouter({ database, cancel: async () => {}, createEvent: async (_req, _actor, _event, _topic, initial) => {
    if (!initial) { state.creates++; if (state.error) throw Object.assign(new Error(), { code: state.error }); return { conversation: { id: target } }; }
    state.sends.push(initial.clientMessageId);
    if (state.failSend) { state.failSend = false; throw new Error('send failed'); }
    return { conversation: { id: target }, message: { id: message } };
  } }));
  app.use((err, _req, res, _next) => res.status(err.status || 500).json({ code: err.code }));
  const server = app.listen(0); t.after(() => server.close());
  async function request(body = valid, headers = {}, suffix = 'handover', method = 'POST') {
    const response = await fetch(`http://127.0.0.1:${server.address().port}/conversations/${source}/${suffix}`, { method, headers: { 'content-type': 'application/json', 'Idempotency-Key': 'key', ...headers }, ...(method === 'POST' ? { body: JSON.stringify(body) } : {}) });
    return { status: response.status, body: await response.json() };
  }
  return { state, request };
}

test('consent, ownership, replay and polling', async t => {
  const { state, request } = await fixture(t);
  assert.equal((await request({ ...valid, shareSummary: false })).status, 422);
  const { shareSummary, ...missing } = valid;
  assert.equal((await request(missing)).status, 422);
  assert.equal(state.sends.length, 0);
  assert.equal((await request(valid, { 'test-user': 'other' })).status, 404);
  assert.equal((await request(valid, { 'test-role': 'ORGANIZER' })).status, 403);
  const first = await request(), replay = await request();
  assert.equal(first.status, 201); assert.equal(replay.status, 200);
  assert.deepEqual(replay.body, first.body); assert.equal(state.creates, 1); assert.equal(state.sends.length, 1);
  assert.equal((await request({ ...valid, summary: 'different' })).status, 409);
  const poll = await request(valid, {}, `handovers/${first.body.operationId}`, 'GET');
  assert.deepEqual(poll.body, first.body); assert.equal(state.sends.length, 1);
});

test('partial send recovers with the same message id', async t => {
  const { state, request } = await fixture(t); state.failSend = true;
  const first = await request();
  assert.equal(first.body.status, 'CONVERSATION_CREATED'); assert.equal(first.body.messageSent, false);
  assert.equal(first.body.targetConversationId, target);
  const replay = await request();
  assert.equal(replay.body.status, 'DELIVERED'); assert.equal(state.sends[0], state.sends[1]); assert.equal(state.creates, 1);
});

for (const [code, status, expected] of [['PRE_SALE_DAILY_LIMIT', 429, 'PRE_SALE_DAILY_LIMIT'], ['EVENT_UNAVAILABLE_FOR_CHAT', 409, 'HANDOVER_UNAVAILABLE']]) {
  test(`${code} fails safely`, async t => {
    const { state, request } = await fixture(t); state.error = code;
    const result = await request();
    assert.equal(result.status, status); assert.equal(result.body.code, expected);
    assert.equal(state.rows.get('key').status, 'FAILED'); assert.deepEqual(state.history, ['original']); assert.equal(state.sends.length, 0);
  });
}
