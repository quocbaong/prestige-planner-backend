const test = require('node:test');
const assert = require('node:assert/strict');
const { sendAiMessage } = require('../src/ai/aiSend');
const { registerRunActions } = require('../src/ai/runActions');
function fixture(role = 'ATTENDEE', flag = true) {
  const state = { writes: [], registrations: 0 };
  const db = { async connect() { return { query: db.query, release() {} }; }, async query(sql, a = []) {
    if (['BEGIN', 'COMMIT', 'ROLLBACK'].includes(sql) || sql.includes('pg_advisory')) return {};
    if (sql.includes('FROM messages WHERE sender_id')) return { rowCount: state.message ? 1 : 0, rows: state.message ? [state.message] : [] };
    if (sql.includes('FROM ai_turns t JOIN')) return { rowCount: 1, rows: [state.run] };
    if (sql.startsWith('SELECT 1 FROM ai_turns')) return { rowCount: 0 };
    if (sql.startsWith('SELECT ai_lifecycle')) return { rows: [{ ai_lifecycle: 'OPEN' }] };
    if (sql.startsWith('UPDATE conversations')) { state.writes.push('conversation'); return { rows: [{ last_message_seq: 1 }] }; }
    if (sql.startsWith('INSERT INTO messages')) { state.writes.push('message'); state.message = { id: a[0], conversation_id: a[1], seq: 1, sender_id: a[3], client_message_id: a[5], kind: 'TEXT', body: a[6] }; return { rows: [state.message] }; }
    if (sql.startsWith('INSERT INTO ai_turns')) { state.writes.push('turn'); return {}; }
    if (sql.startsWith('INSERT INTO ai_run_projections')) { state.writes.push('run'); state.run = { id: a[0], turn_id: a[1], attempt: 1, execution_status: 'QUEUED', delivery_status: 'PENDING', version: 1, deadline_at: a[2] || new Date() }; return { rows: [state.run] }; }
    if (sql.startsWith('INSERT INTO ai_dispatch_outbox')) { state.writes.push('outbox'); state.dispatch = JSON.parse(a[3]); return {}; }
    throw new Error('Unexpected SQL');
  } };
  const authorizationClient = { async register() { state.registrations++; if (state.fail) throw new Error('secret-token'); return { authorizationRef: '11111111-1111-4111-8111-111111111111' }; }, async revoke() {} };
  return { state, db, options: { conversation: { id: 'conversation', ai_lifecycle: 'OPEN', participant_role: role }, actor: 'user', role, body: { clientMessageId: 'key', kind: 'TEXT', body: 'hello' }, enabled: true, delegatedEnabled: flag, userToken: 'secret-token', authorizationClient, aiClient: { checkQuota: async () => ({ allowed: true }) }, requireParticipant: async () => {} } };
}
test('attendee dispatch contains only reference and replay does not register', async () => {
  const { state, db, options } = fixture(); await sendAiMessage(db, options); await sendAiMessage(db, options);
  assert.equal(state.registrations, 1); assert.equal(state.dispatch.authorizationMode, 'DELEGATED'); assert.ok(state.dispatch.authorizationRef); assert.doesNotMatch(JSON.stringify(state.dispatch), /secret-token/);
});
test('organizer and disabled flag use public mode', async () => {
  for (const [role, flag] of [['ORGANIZER', true], ['ATTENDEE', false]]) { const { state, db, options } = fixture(role, flag); await sendAiMessage(db, options); assert.equal(state.dispatch.authorizationMode, 'PUBLIC_RAG'); assert.equal(state.dispatch.authorizationRef, null); assert.equal(state.registrations, 0); }
});
test('registration failure fails closed without writes or token in logs', async () => {
  const { state, db, options } = fixture(); state.fail = true; const logs = []; const original = console.log; console.log = x => logs.push(x);
  try { await assert.rejects(sendAiMessage(db, options), { status: 503, code: 'AI_AUTHORIZATION_UNAVAILABLE' }); } finally { console.log = original; }
  assert.deepEqual(state.writes, []); assert.doesNotMatch(JSON.stringify(logs), /secret-token/);
});
test('cancel revokes the bound intent after commit', async () => {
  const id = '11111111-1111-4111-8111-111111111111', runId = '22222222-2222-4222-8222-222222222222', ref = '33333333-3333-4333-8333-333333333333';
  let handler, committed = false, revoked;
  const client = { release() {}, async query(sql) {
    if (sql === 'COMMIT') { committed = true; return {}; }
    if (sql.startsWith('SELECT c.*')) return { rowCount: 1, rows: [{}] };
    if (sql.startsWith('SELECT p.*')) return { rowCount: 1, rows: [{ id: runId, turn_id: id, current_run_id: runId, version: 1, execution_status: 'RUNNING', authorization_ref: ref }] };
    if (sql.startsWith('SELECT request_hash')) return { rowCount: 0 };
    if (sql.startsWith('UPDATE ai_run_projections')) return { rows: [{ id: runId, turn_id: id, version: 2, execution_status: 'CANCELLED' }] };
    return {};
  } };
  registerRunActions({ get() {}, post(path, fn) { if (path.endsWith('/cancel')) handler = fn; } }, { database: { connect: async () => client }, enabled: () => true, emit() {}, authorizationClient: { async revoke(...args) { assert.equal(committed, true); revoked = args; } } });
  await new Promise((resolve, reject) => handler({ auth: { userId: 'owner' }, params: { id, runId }, get: () => 'key', body: { expectedVersion: 1 } }, { status() { return this; }, json() { resolve(); } }, reject));
  assert.deepEqual(revoked, [ref, `revoke:${runId}`, 'RUN_TERMINAL']);
});
test('revoke failure log excludes exception details', async () => {
  const { revokeRun } = require('../src/integration/authAuthorizationClient');
  const logs = [], original = console.log;
  console.log = line => logs.push(line);
  try { await revokeRun('ref', 'run', { revoke: async () => { throw new Error('secret-token'); } }); }
  finally { console.log = original; }
  assert.equal(logs.length, 1);
  assert.doesNotMatch(logs[0], /secret-token/);
});
