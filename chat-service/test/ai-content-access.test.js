const test = require('node:test');
const assert = require('node:assert/strict');
const { createContentAccess, checkMessages } = require('../src/ai/contentAccess');
const { messagesWithTurns } = require('../src/ai/history');
const { invalidate } = require('../src/ai/internalRoutes');
const ref = { owner: 'ai-service', resourceType: 'DOCUMENT', resourceId: 'doc', revision: '1', accessScope: 'PUBLIC' };
const id = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa';
test('content access client validates response and scoped identity', async () => {
  let scope, subject;
  const check = createContentAccess({ baseUrl: 'http://ai', token: async (...args) => { scope = args; return 'jwt'; }, fetchImpl: async (_url, options) => { subject = JSON.parse(options.body).subjectId; return { ok: true, json: async () => ({ checkedAt: '2026-11-18T00:00:00Z', results: JSON.parse(options.body).refs.map(ref => ({ ref, available: true, reasonCode: null })) }) }; } });
  assert.equal((await check([ref], 'owner'))[0].available, true);
  assert.equal(subject, 'owner');
  assert.deepEqual(scope, ['ai-service', 'ai:content-access:check']);
  const malformed = createContentAccess({ baseUrl: 'http://ai', token: async () => 'x', fetchImpl: async () => ({ ok: true, json: async () => ({ checkedAt: 'bad', results: [] }) }) });
  await assert.rejects(malformed([ref]));
});
test('history persists confirmed withdrawal, but only withholds unverified content', async () => {
  for (const reason of ['WITHDRAWN', 'UNKNOWN']) {
    let updates = 0, committed = false; const emitted = [];
    const client = { release() {}, async query(sql) { if (sql === 'COMMIT') committed = true; if (sql.startsWith('UPDATE messages')) { updates++; return { rows: [{ id, seq: '2' }] }; } return { rows: [] }; } };
    const db = { connect: async () => client, async query(sql) { if (sql.startsWith('SELECT ai_owner_id')) return { rows: [{ ai_owner_id: 'owner' }] }; if (sql.startsWith('SELECT id, content_status')) return { rows: [{ id, content_status: null }] }; throw Error(sql); } };
    const rows = [{ id, seq: '2', sender_role: 'AI_ASSISTANT', body: 'private', payload: {}, content_access_refs: [ref] }];
    const result = await messagesWithTurns(db, 'conversation', rows, async (_refs, subjectId) => { assert.equal(subjectId, 'owner'); return [{ ref, available: false, reasonCode: reason }]; }, async (...event) => { assert.equal(committed, true); emitted.push(event); });
    assert.equal(result[0].body, null); assert.equal(result[0].payload, null); assert.equal(result[0].contentStatus, 'REDACTED');
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(updates, reason === 'WITHDRAWN' ? 1 : 0);
    assert.deepEqual(emitted, reason === 'WITHDRAWN' ? [['conversation', 'message:redacted', { conversationId: 'conversation', messageId: id, contentStatus: 'REDACTED' }]] : []);
  }
});
test('check failures withhold and do not classify as revoked', async () => {
  assert.equal((await checkMessages([{ id, content_access_refs: [ref] }], async () => { throw Error('offline'); })).get(id), 'UNVERIFIED');
});
test('invalidation is idempotent and rejects changed body', async () => {
  const event = { schemaVersion: 1, eventId: id, occurredAt: '2026-11-18T00:00:00Z', reason: 'WITHDRAWN', refs: [{ owner: ref.owner, resourceType: ref.resourceType, resourceId: ref.resourceId }] };
  let prior, updates = 0, committed = false; const emitted = [];
  const client = { release() {}, async query(sql, args = []) {
    if (sql === 'BEGIN') committed = false;
    if (sql === 'COMMIT') committed = true;
    if (sql.startsWith('SELECT request_hash')) return { rowCount: prior ? 1 : 0, rows: prior ? [prior] : [] };
    if (sql.startsWith('UPDATE messages')) { updates++; return { rows: [{ id, conversation_id: 'conversation', seq: '2' }] }; }
    if (sql.startsWith('INSERT INTO chat_idempotency_keys')) prior = { request_hash: args[1], response: JSON.parse(args[2]) };
    return { rows: [] };
  } };
  const deps = { database: { connect: async () => client }, emit: async (...event) => { assert.equal(committed, true); emitted.push(event); } };
  assert.deepEqual(await invalidate(deps, event, id), { accepted: true, redactedCount: 1 });
  await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(await invalidate(deps, event, id), { accepted: true, redactedCount: 1 });
  await assert.rejects(invalidate(deps, { ...event, reason: 'DELETED' }, id), { status: 409, code: 'IDEMPOTENCY_CONFLICT' });
  assert.equal(updates, 1); assert.equal(emitted.length, 1);
});

test('context excludes withdrawn and unverified assistant messages', async () => {
  const { getContext } = require('../src/ai/context');
  const source = 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb';
  const binding = { current_run_id: id, source_message_id: source, execution_status: 'RUNNING', turn_status: 'RUNNING', deadline_at: new Date(Date.now() + 60000), type: 'AI_CHAT', active_participant: true, ai_owner_id: 'owner', conversation_id: 'conversation', dispatch_body: { authorizationMode: 'PUBLIC_RAG', contextRefs: [] } };
  const db = { async query(sql) { if (sql.includes('FROM ai_run_projections')) return { rowCount: 1, rows: [binding] }; return { rows: [{ id: 'answer', sender_role: 'AI_ASSISTANT', body: 'secret', content_access_refs: [ref] }, { id: source, sender_role: 'ATTENDEE', body: 'question' }] }; } };
  for (const reason of ['WITHDRAWN', 'UNKNOWN']) {
    const response = await getContext(db, async () => ({ allowed: true, checkedAt: 'now' }), { runId: id, sourceMessageId: source, maxMessages: 10, maxInputTokens: 1000 }, async (_refs, subjectId) => { assert.equal(subjectId, 'owner'); return [{ ref, available: false, reasonCode: reason }]; });
    assert.deepEqual(response.messages.map(message => message.body), ['question']);
  }
});
