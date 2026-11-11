const assert = require('node:assert/strict');
const test = require('node:test');

let row;
const client = {
  async query(sql) {
    if (sql.startsWith('SELECT id, aggregate_id')) return { rowCount: row.status === 'PENDING' ? 1 : 0, rows: [row] };
    if (sql.includes('retry_count=retry_count+1')) row.retry_count++;
    if (sql.includes("status='PUBLISHED'")) row.status = 'PUBLISHED';
    return { rowCount: 1 };
  },
  release() {}
};
const dependencyPath = require.resolve('../src/config/dependencies');
require.cache[dependencyPath] = { id: dependencyPath, filename: dependencyPath, loaded: true,
  exports: { database: { connect: async () => client } } };
const { publishPending } = require('../src/integration/outboxPublisher');

test('failed sends count retries; a later successful attempt publishes the event', async () => {
  row = { id: 'event-1', aggregate_id: 'conversation-1', payload: { eventType: 'MessageReceived' }, status: 'PENDING', retry_count: 0 };
  const error = new Error('Kafka unavailable');
  await assert.rejects(publishPending({ runOnce: true, producer: { connect: async () => {}, send: async () => { throw error; } } }), error);
  assert.equal(row.status, 'PENDING');
  assert.equal(row.retry_count, 1);
  let calls = 0;
  await publishPending({ runOnce: true, producer: { connect: async () => {}, send: async () => { calls++; } } });
  assert.equal(calls, 1);
  assert.equal(row.status, 'PUBLISHED');
  assert.equal(row.retry_count, 1);
});

test('connection failure does not count as a failed event send', async () => {
  row = { id: 'event-2', status: 'PENDING', retry_count: 0 };
  await assert.rejects(publishPending({ runOnce: true, producer: { connect: async () => { throw new Error('offline'); } } }), /offline/);
  assert.equal(row.retry_count, 0);
});
