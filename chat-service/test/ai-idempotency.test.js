const test = require('node:test');
const assert = require('node:assert/strict');
const { validateKey, hashBody, lookup } = require('../src/ai/idempotency');

test('validates keys and hashes normalized objects', () => {
  assert.equal(validateKey('key.1:-_'), 'key.1:-_');
  for (const key of ['', 'bad key', 'x'.repeat(65), undefined]) assert.throws(() => validateKey(key), { code: 'AI_INPUT_INVALID' });
  assert.equal(hashBody({ b: 2, a: 1 }), hashBody({ a: 1, b: 2 }));
});
test('detects a changed request on replay', async () => {
  const client = { query: async sql => sql.startsWith('SELECT request_hash') ? { rowCount: 1, rows: [{ request_hash: hashBody({ a: 1 }), response: { id: '1' } }] } : { rowCount: 0 } };
  assert.deepEqual(await lookup(client, 'a', 'op', 'key', hashBody({ a: 1 })), { id: '1' });
  await assert.rejects(lookup(client, 'a', 'op', 'key', hashBody({ a: 2 })), { code: 'IDEMPOTENCY_CONFLICT' });
});
