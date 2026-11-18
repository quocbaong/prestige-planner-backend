const test = require('node:test');
const assert = require('node:assert/strict');
const express = require('express');

test('AI history recovers turns, committed and redacted answers in both paging modes', async t => {
  const id = '00000000-0000-4000-8000-000000000001';
  const payload = { schemaVersion: 1, turnId: 'turn', runId: 'run', outcome: 'ANSWERED', citations: [], cards: [] };
  const conversation = { id, type: 'AI_CHAT', ai_context: null, locale: 'vi-VN', ai_lifecycle: 'OPEN', version: 2 };
  const run = { id: 'run', turn_id: 'turn', attempt: 1, execution_status: 'FAILED', delivery_status: 'SUPPRESSED',
    error_code: 'AI_PROVIDER_UNAVAILABLE', retryable: true, version: 3 };
  const rows = [
    { id: 'user', seq: '9007199254740993', sender_role: 'ATTENDEE', body: 'question' },
    { id: 'answer', seq: '9007199254740994', sender_role: 'AI_ASSISTANT', body: 'answer', payload, content_status: null },
    { id: 'redacted', seq: '9007199254740995', sender_role: 'AI_ASSISTANT', body: 'secret', payload, content_status: 'REDACTED' },
  ];
  let active = false, human = false, denied = false;
  const database = { async query(sql) {
    if (sql.includes('SELECT c.*, p.role')) return denied ? { rowCount: 0, rows: [] } : { rowCount: 1, rows: [human ? { id, type: 'HUMAN_CHAT' } : conversation] };
    if (sql.includes('FROM conversation_participants WHERE')) return { rows: [{ user_id: 'owner', role: 'ATTENDEE' }] };
    if (sql.includes('FROM user_blocks')) return { rows: [] };
    if (sql.includes('SELECT p.* FROM ai_turns')) return { rows: active ? [{ ...run, execution_status: 'RUNNING' }] : [] };
    if (sql.includes('SELECT t.id AS ai_turn_id')) return { rows: [{ ...run, ai_turn_id: 'turn', source_message_id: 'user', accepted_message_id: null }] };
    if (sql.includes('FROM messages') && sql.includes('ORDER BY seq')) return { rows: human ? [{ id: 'human', seq: '1', sender_role: 'ORGANIZER', body: 'hello' }] : rows };
    if (sql.includes('FROM conversations c JOIN conversation_participants')) return { rows: [{ ...conversation, cursor_at: '2026-01-01T00:00:00Z' }] };
    throw new Error(`Unexpected query: ${sql}`);
  } };
  const dep = require.resolve('../src/config/dependencies');
  const previous = require.cache[dep];
  require.cache[dep] = { id: dep, filename: dep, loaded: true, exports: { database } };
  t.after(() => { if (previous) require.cache[dep] = previous; else delete require.cache[dep]; });
  const { router } = require('../src/routes/conversationRoutes');
  const app = express();
  app.use((req, res, next) => { req.auth = { userId: 'owner' }; next(); });
  app.use(router);
  app.use((err, req, res, next) => res.status(err.status || 500).json({ code: err.code }));
  const server = app.listen(0); t.after(() => server.close());
  const base = `http://127.0.0.1:${server.address().port}/conversations`;
  const get = async path => (await fetch(base + path)).json();
  const detail = await get(`/${id}`);
  assert.equal(detail.activeAiRun, null);
  assert.equal(detail.conversation.aiLifecycle, 'OPEN');
  assert.equal(detail.conversation.version, 2);
  assert.deepEqual(detail.participants, [{ user_id: 'owner', role: 'ATTENDEE' }]);
  active = true;
  assert.equal((await get(`/${id}`)).activeAiRun.status, 'RUNNING');
  assert.equal((await get('?type=AI_CHAT')).conversations[0].aiLifecycle, 'OPEN');
  for (const query of ['', '?sinceSeq=0']) {
    const page = await get(`/${id}/messages${query}`);
    assert.equal(page.messages[0].seq, '9007199254740993');
    assert.equal(page.messages[0].aiTurn.currentRun.status, 'FAILED');
    assert.equal(page.messages[0].aiTurn.currentRun.retryable, true);
    assert.equal(page.messages[0].aiTurn.acceptedMessageId, null);
    assert.deepEqual(page.messages[1].payload, payload);
    assert.equal(page.messages[1].contentStatus, 'AVAILABLE');
    assert.equal(page.messages[2].id, 'redacted');
    assert.equal(page.messages[2].seq, '9007199254740995');
    assert.equal(page.messages[2].body, null);
    assert.equal(page.messages[2].payload, null);
    assert.equal(page.messages[2].contentStatus, 'REDACTED');
  }
  denied = true;
  assert.equal((await fetch(`${base}/${id}/messages`)).status, 403);
  denied = false; human = true;
  assert.deepEqual(await get(`/${id}/messages`), { messages: [{ id: 'human', seq: '1', sender_role: 'ORGANIZER', body: 'hello' }], hasMore: false, nextBeforeSeq: null });
  assert.deepEqual(Object.keys(await get(`/${id}`)).sort(), ['blockStatus', 'conversation', 'participants']);
});
