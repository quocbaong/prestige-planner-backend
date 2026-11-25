const test = require('node:test');
const assert = require('node:assert/strict');
const express = require('express');
const { createRouter } = require('../src/ai/aiConversations');

function fixture() {
  const conversations = new Map(), participants = new Map(), keys = new Map(), events = [], withMessages = new Set();
  let enabled = true, active = false, denied = false;
  const client = { release() {}, async query(sql, a = []) {
    if (sql === 'BEGIN' || sql === 'ROLLBACK' || sql.startsWith('SELECT pg_advisory') || sql.startsWith('DELETE FROM chat_idempotency')) return { rowCount: 0 };
    if (sql === 'COMMIT') { events.push('commit'); return { rowCount: 0 }; }
    if (sql.startsWith('SELECT request_hash')) { const row = keys.get(a.slice(0, 3).join('|')); return { rowCount: row ? 1 : 0, rows: row ? [row] : [] }; }
    if (sql.startsWith('INSERT INTO chat_idempotency')) { keys.set(a.slice(0, 3).join('|'), { request_hash: a[3], response: JSON.parse(a[4]) }); return { rowCount: 1 }; }
    if (sql.startsWith('INSERT INTO conversations')) { const row = { id: a[0], ai_owner_id: a[1], ai_context: a[2] ? JSON.parse(a[2]) : null, locale: a[3], ai_lifecycle: 'OPEN', version: 1, created_at: 'now', updated_at: 'now' }; conversations.set(row.id, row); return { rowCount: 1, rows: [row] }; }
    if (sql.startsWith('INSERT INTO conversation_participants')) { participants.set(a[0], [a[1], a[2]]); return { rowCount: 1 }; }
    if (sql.startsWith('SELECT c.*')) { const row = conversations.get(a[0]); const ok = row && row.ai_owner_id === a[1] && participants.get(a[0])?.[0] === a[1]; return { rowCount: ok ? 1 : 0, rows: ok ? [row] : [] }; }
    if (sql.startsWith('SELECT 1 FROM ai_turns')) return { rowCount: active ? 1 : 0 };
    if (sql.startsWith('SELECT * FROM conversations c WHERE')) {
      const ctx = a[1] ? JSON.parse(a[1]) : null;
      const row = [...conversations.values()].reverse().find(r => r.ai_owner_id === a[0] && r.ai_lifecycle === 'OPEN' &&
        JSON.stringify(r.ai_context) === JSON.stringify(ctx) && r.locale === a[2] && !withMessages.has(r.id));
      return { rowCount: row ? 1 : 0, rows: row ? [row] : [] };
    }
    if (sql.startsWith('UPDATE conversations')) { const row = conversations.get(a[0]); row.ai_lifecycle = 'ARCHIVED'; row.version++; return { rowCount: 1, rows: [row] }; }
    throw new Error('Unexpected query');
  } };
  const app = express(); app.use(express.json());
  app.use((req, _res, next) => { req.auth = { userId: req.get('test-user') || 'owner', role: req.get('test-role') || 'ATTENDEE' }; next(); });
  app.use(createRouter({ database: { connect: async () => client }, enabled: () => enabled, verifyEvent: async () => { if (denied) throw Object.assign(new Error('Not visible'), { status: 403 }); }, emitUpdate: () => { events.push('emit'); } }));
  app.use((error, _req, res, _next) => res.status(error.status || 500).json({ code: error.code }));
  const server = app.listen(0);
  async function post(path, key, body, headers = {}) { const response = await fetch(`http://127.0.0.1:${server.address().port}${path}`, { method: 'POST', headers: { 'content-type': 'application/json', 'Idempotency-Key': key, ...headers }, body: JSON.stringify(body) }); return { status: response.status, body: await response.json() }; }
  return { server, post, conversations, withMessages, participants, events, setEnabled: v => { enabled = v; }, setActive: v => { active = v; }, setDenied: v => { denied = v; } };
}
test('create replay, conflicts and permissions', async t => {
  const f = fixture(); t.after(() => f.server.close());
  const first = await f.post('/ai/conversations', 'key', {}); assert.equal(first.status, 201);
  const replay = await f.post('/ai/conversations', 'key', { locale: 'vi-VN' }); assert.equal(replay.status, 200); assert.equal(replay.body.id, first.body.id);
  assert.equal((await f.post('/ai/conversations', 'key', { locale: 'en-US' })).body.code, 'IDEMPOTENCY_CONFLICT');
  assert.equal((await f.post('/ai/conversations', 'other', {}, { 'test-role': 'VENDOR' })).status, 403);
  assert.equal((await f.post('/ai/conversations', 'other', { extra: true })).status, 422);
  f.setDenied(true); assert.equal((await f.post('/ai/conversations', 'event', { context: { type: 'EVENT', eventId: '12345678-1234-1234-1234-123456789abc' } })).status, 403);
  assert.equal(f.conversations.size, 1); assert.deepEqual(f.participants.get(first.body.id), ['owner', 'ATTENDEE']);
  f.setEnabled(false); assert.equal((await f.post('/ai/conversations', 'other', {})).body.code, 'AI_DISABLED');
});
test('archive enforces owner and version, blocks active turns and emits after commit', async t => {
  const f = fixture(); t.after(() => f.server.close());
  const created = await f.post('/ai/conversations', 'create', {}); const path = `/ai/conversations/${created.body.id}/archive`;
  assert.equal((await f.post(path, 'a', { expectedVersion: 1 }, { 'test-user': 'other' })).status, 404);
  assert.equal((await f.post(path, 'a', { expectedVersion: 2 })).body.code, 'VERSION_CONFLICT');
  f.setActive(true); assert.equal((await f.post(path, 'a', { expectedVersion: 1 })).body.code, 'AI_TURN_IN_PROGRESS');
  f.setActive(false); const archived = await f.post(path, 'a', { expectedVersion: 1 });
  assert.equal(archived.body.aiLifecycle, 'ARCHIVED'); assert.equal(archived.body.version, 2); assert.deepEqual(f.events.slice(-2), ['commit', 'emit']);
  assert.deepEqual((await f.post(path, 'a', { expectedVersion: 1 })).body, archived.body);
});

// Live 2026-11-26: every panel remount, "Mới" tap and old mobile build created another AI conversation,
// leaving ~12 empty ones per tester. An open, empty conversation with the same context is reused.
test('create reuses the caller own open empty conversation with the same context', async t => {
  const f = fixture(); t.after(() => f.server.close());
  const event = { context: { type: 'EVENT', eventId: '12345678-1234-1234-1234-123456789abc' } };
  const first = await f.post('/ai/conversations', 'k1', {});
  const again = await f.post('/ai/conversations', 'k2', {});
  assert.equal(again.body.id, first.body.id); assert.equal(f.conversations.size, 1);
  const forEvent = await f.post('/ai/conversations', 'k3', event);
  assert.notEqual(forEvent.body.id, first.body.id);
  assert.equal((await f.post('/ai/conversations', 'k4', {}, { 'test-user': 'someone-else' })).status, 201);
  f.withMessages.add(first.body.id);
  const fresh = await f.post('/ai/conversations', 'k5', {});
  assert.equal(fresh.status, 201); assert.notEqual(fresh.body.id, first.body.id);
  assert.equal((await f.post('/ai/conversations', 'k2', {})).body.id, first.body.id);
});
