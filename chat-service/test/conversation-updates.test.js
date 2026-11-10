const assert = require('node:assert/strict');
const { EventEmitter } = require('node:events');
const test = require('node:test');

test('conversation updates include participants and preserve each recipient\'s state', async t => {
  const events = [];
  const participants = [
    { user_id: 'organizer', role: 'ORGANIZER', display_name: 'Organizer', avatar_url: null, participant_badge: null, registration_code: null },
    { user_id: 'vendor', role: 'VENDOR', display_name: 'Vendor', avatar_url: 'https://example.test/avatar.png', participant_badge: null, registration_code: null }
  ];
  class FakeSocketServer {
    adapter() {}
    use() {}
    on() {}
    to(room) { return { emit: (event, payload) => events.push({ room, event, payload }) }; }
    close(callback) { callback(); }
  }
  class FakeRedis extends EventEmitter {
    async connect() {}
    disconnect() {}
  }
  const database = { query: async (sql, args) => {
    assert.match(sql, /jsonb_agg/);
    assert.match(sql, /member\.left_at IS NULL/);
    assert.deepEqual(args, ['conversation-1']);
    return { rows: [
      { id: 'conversation-1', user_id: 'organizer', unread_count: 2, muted: false, participants, vendor_id: 'vendor', organizer_id: 'organizer' },
      { id: 'conversation-1', user_id: 'vendor', unread_count: 0, muted: true, participants, vendor_id: 'vendor', organizer_id: 'organizer' }
    ] };
  } };
  for (const [name, exports] of [
    ['socket.io', { Server: FakeSocketServer }],
    ['ioredis', FakeRedis],
    ['@socket.io/redis-adapter', { createAdapter: () => ({}) }],
    ['../src/config/dependencies', { database }]
  ]) {
    const id = require.resolve(name);
    const previous = require.cache[id];
    require.cache[id] = { id, filename: id, loaded: true, exports };
    t.after(() => { if (previous) require.cache[id] = previous; else delete require.cache[id]; });
  }
  const realtime = require('../src/realtime/realtime');
  await realtime.startRealtime({});
  t.after(() => realtime.stopRealtime());
  await realtime.emitConversationUpdated('conversation-1');
  assert.equal(events.length, 2);
  assert.equal(events[0].room, 'user:organizer');
  assert.equal(events[1].room, 'user:vendor');
  assert.equal(events[0].event, 'conversation:updated');
  assert.equal(events[0].payload.conversation.unread_count, 2);
  assert.equal(events[1].payload.conversation.unread_count, 0);
  assert.equal(events[1].payload.conversation.muted, true);
  assert.deepEqual(events[0].payload.conversation.participants, participants);
  assert.deepEqual(events[1].payload.conversation.participants, participants);
  assert.equal(events[0].payload.conversation.vendor_id, 'vendor');
  assert.equal('user_id' in events[0].payload.conversation, false);
});
