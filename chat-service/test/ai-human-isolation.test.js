const test = require('node:test');
const assert = require('node:assert/strict');
const express = require('express');

test('conversation list scopes types, cursors, filters and unread messages', async t => {
  const queries = [];
  const database = { query: async (sql, args) => {
    queries.push({ sql, args });
    return { rows: [{ id: '00000000-0000-4000-8000-000000000001', cursor_at: '2026-01-01T00:00:00Z' },
      { id: '00000000-0000-4000-8000-000000000002', cursor_at: '2025-01-01T00:00:00Z' }] };
  } };
  const dep = require.resolve('../src/config/dependencies');
  const previous = require.cache[dep];
  require.cache[dep] = { id: dep, filename: dep, loaded: true, exports: { database } };
  t.after(() => { if (previous) require.cache[dep] = previous; else delete require.cache[dep]; });
  const { router, requireParticipant } = require('../src/routes/conversationRoutes');
  await assert.rejects(requireParticipant({ query: async () => ({ rowCount: 1, rows: [{ type: 'AI_CHAT' }] }) }, 'id', 'owner'),
    { code: 'INVALID_REQUEST' });
  const app = express();
  app.use((req, res, next) => { req.auth = { userId: 'owner' }; next(); });
  app.use(router);
  app.use((err, req, res, next) => { res.status(err.status || 500).json({ code: err.code }); });
  const server = app.listen(0);
  t.after(() => server.close());
  const base = `http://127.0.0.1:${server.address().port}`;
  const response = await fetch(`${base}/conversations?limit=1`);
  const page = await response.json();
  assert.equal(response.status, 200);
  assert.deepEqual(Object.keys(page).sort(), ['conversations', 'hasMore', 'nextCursor']);
  assert.equal(queries[0].args[5], 'HUMAN_CHAT');
  assert.match(queries[0].sql, /c\.type = \$6/);
  assert.match(queries[0].sql, /p\.user_id = \$1 AND p\.left_at IS NULL/);
  assert.match(queries[0].sql, /c\.type = 'HUMAN_CHAT' AND c\.context_type = 'EVENT'/);
  assert.match(queries[0].sql, /m\.sender_role = 'AI_ASSISTANT'/);
  assert.match(queries[0].sql, /ORDER BY COALESCE\(c\.last_message_at, c\.created_at\) DESC, c\.id DESC/);
  assert.equal((await fetch(`${base}/conversations?type=AI_CHAT&cursor=${page.nextCursor}`)).status, 400);
  assert.equal((await fetch(`${base}/conversations?type=OTHER`)).status, 400);
  assert.equal((await fetch(`${base}/conversations?type=AI_CHAT`)).status, 200);
  assert.equal(queries.at(-1).args[5], 'AI_CHAT');
  await fetch(`${base}/unread-count`);
  assert.match(queries.at(-1).sql, /JOIN conversations c ON c\.id = m\.conversation_id/);
  assert.match(queries.at(-1).sql, /c\.type = 'HUMAN_CHAT'/);
  assert.match(queries.at(-1).sql, /m\.sender_id <> p\.user_id/);
});

test('workers restrict conversation queries to human chat', async t => {
  const queries = [];
  const query = async sql => {
    queries.push(sql);
    if (sql.includes('activated_at FROM')) return { rowCount: 1, rows: [{ activated_at: null }] };
    return { rowCount: 0, rows: [] };
  };
  const client = { query, release() {} };
  const database = { query, connect: async () => client };
  const dep = require.resolve('../src/config/dependencies');
  const previous = require.cache[dep];
  require.cache[dep] = { id: dep, filename: dep, loaded: true, exports: { database } };
  t.after(() => { if (previous) require.cache[dep] = previous; else delete require.cache[dep]; });
  const lifecycle = require('../src/integration/lifecycleWorker');
  const sla = require('../src/integration/vendorSlaWorker');
  const { processOrderEvent } = require('../src/integration/orderEvents');
  await lifecycle.sweepInquiryLifecycle();
  await lifecycle.sweepDatedLifecycle();
  await sla.verifyVendorSlaSchema();
  await sla.sweepExpired({ runOnce: true });
  // The inbox insert must be accepted to reach the order lookup.
  client.query = async sql => {
    if (sql.includes('INSERT INTO inbox_events')) return { rowCount: 1, rows: [{}] };
    return query(sql);
  };
  const id = '00000000-0000-4000-8000-000000000001';
  await processOrderEvent({ eventType: 'registration.confirmed', eventId: id, payload: { attendee: { id }, event: { id } } });
  const relevant = queries.filter(sql => /(?:FROM|UPDATE) conversations|FROM vendor_sla_trackers s JOIN conversations/.test(sql) && !sql.includes('LIMIT 0'));
  assert.equal(relevant.length, 7);
  for (const sql of relevant) assert.match(sql, /(?:c\.)?type\s*=\s*'HUMAN_CHAT'/);
});
