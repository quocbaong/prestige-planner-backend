const { createHash } = require('node:crypto');
const { fail } = require('./errors');

function validateKey(key) {
  if (typeof key !== 'string' || !/^[A-Za-z0-9._:-]{1,64}$/.test(key)) {
    throw fail(422, 'AI_INPUT_INVALID', 'Invalid Idempotency-Key');
  }
  return key;
}
function hashBody(body) {
  const canonical = value => Array.isArray(value) ? value.map(canonical) :
    value && typeof value === 'object' ? Object.fromEntries(Object.keys(value).sort().map(key => [key, canonical(value[key])])) : value;
  return createHash('sha256').update(JSON.stringify(canonical(body))).digest('hex');
}
async function lookup(client, actor, operation, key, hash) {
  await client.query('SELECT pg_advisory_xact_lock(hashtextextended($1, 0))', [JSON.stringify([actor, operation, key])]);
  await client.query('DELETE FROM chat_idempotency_keys WHERE actor=$1 AND operation=$2 AND key=$3 AND expires_at <= NOW()', [actor, operation, key]);
  const result = await client.query('SELECT request_hash, response FROM chat_idempotency_keys WHERE actor=$1 AND operation=$2 AND key=$3', [actor, operation, key]);
  if (!result.rowCount) return null;
  if (result.rows[0].request_hash !== hash) throw fail(409, 'IDEMPOTENCY_CONFLICT', 'Idempotency key already used with a different request');
  return result.rows[0].response;
}
async function store(client, actor, operation, key, hash, response) {
  await client.query(`INSERT INTO chat_idempotency_keys (actor,operation,key,request_hash,response,expires_at)
    VALUES ($1,$2,$3,$4,$5,NOW() + INTERVAL '7 days')`, [actor, operation, key, hash, JSON.stringify(response)]);
}
module.exports = { validateKey, hashBody, lookup, store };
