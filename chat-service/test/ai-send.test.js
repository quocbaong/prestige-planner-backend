const test = require('node:test');
const assert = require('node:assert/strict');
const { sendAiMessage, validate } = require('../src/ai/aiSend');
const { createAiClient } = require('../src/ai/aiClient');
function setup() {
  const state = { message: null, run: null, active: false, writes: [], tx: false };
  const db = { async connect() { return { query: db.query, release() {} }; }, async query(sql, args = []) {
    if (sql === 'BEGIN') { state.tx = true; return {}; }
    if (sql === 'COMMIT' || sql === 'ROLLBACK') { state.tx = false; return {}; }
    if (sql.includes('pg_advisory')) return {};
    if (sql.includes('FROM messages WHERE sender_id')) return { rowCount: state.message ? 1 : 0, rows: state.message ? [state.message] : [] };
    if (sql.includes('FROM ai_turns t JOIN')) return { rowCount: state.run ? 1 : 0, rows: state.run ? [state.run] : [] };
    if (sql.startsWith('SELECT 1 FROM ai_turns')) return { rowCount: state.active ? 1 : 0, rows: [] };
    if (sql.startsWith('SELECT ai_lifecycle')) return { rows: [{ ai_lifecycle: 'OPEN', ai_context: null }] };
    if (sql.startsWith('UPDATE conversations')) { state.writes.push('conversation'); return { rows: [{ last_message_seq: '1' }] }; }
    if (sql.startsWith('INSERT INTO messages')) { state.writes.push('message'); state.message = { id: args[0], conversation_id: args[1], seq: args[2], sender_id: args[3], sender_role: args[4], client_message_id: args[5], kind: 'TEXT', body: args[6] }; return { rows: [state.message] }; }
    if (sql.startsWith('INSERT INTO ai_turns')) { state.writes.push('turn'); state.active = true; return {}; }
    if (sql.startsWith('INSERT INTO ai_run_projections')) { state.writes.push('run'); state.run = { id: args[0], turn_id: args[1], attempt: 1, execution_status: 'QUEUED', delivery_status: 'PENDING', version: 1, deadline_at: new Date(), updated_at: new Date() }; return { rows: [state.run] }; }
    if (sql.startsWith('INSERT INTO ai_dispatch_outbox')) { state.writes.push('outbox'); state.dispatch = JSON.parse(args[3]); return {}; }
    throw new Error(`Unexpected SQL: ${sql}`);
  } };
  const options = { conversation: { id: 'conversation', ai_lifecycle: 'OPEN' }, actor: 'user', role: 'ATTENDEE', body: { clientMessageId: 'key', kind: 'TEXT', body: ' hello ' }, correlationId: 'correlation', enabled: true, aiClient: { checkQuota: async () => ({ allowed: true }) }, requireParticipant: async () => ({}) };
  return { state, db, options };
}
test('send atomically records dispatch and replay uses current projection', async () => {
  const { state, db, options } = setup();
  const first = await sendAiMessage(db, options);
  assert.equal(first.created, true); assert.equal(first.message.sender_role, 'ATTENDEE'); assert.equal(first.message.seq, '1');
  assert.equal(first.aiRun.status, 'QUEUED'); assert.equal(first.aiRun.deliveryStatus, 'PENDING');
  assert.deepEqual(state.writes, ['conversation', 'message', 'turn', 'run', 'outbox']);
  assert.equal(state.dispatch.runId, first.aiRun.id); assert.equal(state.dispatch.authorizationRef, null);
  const again = await sendAiMessage(db, options); assert.equal(again.created, false); assert.equal(again.message.id, first.message.id);
  await assert.rejects(sendAiMessage(db, { ...options, body: { ...options.body, body: 'different' } }), { code: 'IDEMPOTENCY_CONFLICT' });
  await assert.rejects(sendAiMessage(db, { ...options, conversation: { id: 'other' } }), { code: 'IDEMPOTENCY_CONFLICT' });
});
test('validation, archived and active requests do not write', async () => {
  for (const body of [{ clientMessageId: 'x', kind: 'TEXT', body: 'x', sender_role: 'ADMIN' }, { clientMessageId: 'x', kind: 'TEXT', body: 'a'.repeat(4001) }]) assert.throws(() => validate(body), { code: 'AI_INPUT_INVALID' });
  const { db, state, options } = setup();
  await assert.rejects(sendAiMessage(db, { ...options, conversation: { id: 'conversation', ai_lifecycle: 'ARCHIVED' } }), { code: 'CONVERSATION_ARCHIVED' });
  state.active = true; await assert.rejects(sendAiMessage(db, options), { code: 'AI_TURN_IN_PROGRESS' }); assert.deepEqual(state.writes, []);
});
test('quota denials and failures never write', async () => {
  for (const code of ['AI_QUOTA_EXCEEDED', 'AI_CONCURRENCY_LIMIT']) {
    const { db, state, options } = setup(); options.aiClient.checkQuota = async () => ({ allowed: false, code, reason: 'LIMIT', retryAfterSeconds: 12 });
    await assert.rejects(sendAiMessage(db, options), error => error.code === code && error.retryAfter === 12); assert.deepEqual(state.writes, []);
  }
  const { db, state, options } = setup(); options.aiClient.checkQuota = async () => { throw new Error('503'); };
  await assert.rejects(sendAiMessage(db, options), { code: 'AI_DISABLED' }); assert.deepEqual(state.writes, []);
});
test('quota client uses service token and times out', async () => {
  const client = createAiClient({ baseUrl: 'http://localhost', token: async () => 'token', fetchImpl: async (_url, request) => { assert.equal(request.headers.Authorization, 'Bearer token'); return { ok: true, json: async () => ({ allowed: true }) }; } });
  assert.equal((await client.checkQuota('user')).allowed, true);
  const slow = createAiClient({ token: () => new Promise(() => {}), timeoutMs: 10 });
  await assert.rejects(slow.checkQuota('user'));
  const unavailable = createAiClient({ baseUrl: 'http://localhost', token: async () => 'token', fetchImpl: async () => ({ ok: false }) });
  await assert.rejects(unavailable.checkQuota('user'));
});
