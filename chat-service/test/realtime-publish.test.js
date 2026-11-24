const assert = require('node:assert/strict');
const http = require('node:http');
const test = require('node:test');
const express = require('express');
const { generateKeyPair, exportJWK, SignJWT } = require('jose');

test('realtime relay authenticates and validates events before emitting', async t => {
  const { privateKey, publicKey } = await generateKeyPair('RS256');
  const key = { ...await exportJWK(publicKey), kid: 'realtime-test', alg: 'RS256', use: 'sig' };
  const jwks = http.createServer((_req, res) => res.end(JSON.stringify({ keys: [key] })));
  await new Promise(resolve => jwks.listen(0, '127.0.0.1', resolve));
  t.after(() => jwks.close());
  process.env.AUTH_JWKS_URI = `http://127.0.0.1:${jwks.address().port}/jwks`;
  process.env.AUTH_ISSUER = 'realtime-test-issuer';
  const { createRealtimePublishRouter } = require('../src/realtime/publishRoutes');
  const calls = [];
  const app = express();
  app.use(express.json());
  app.use((req, _res, next) => { req.correlationId = 'test-correlation'; next(); });
  app.use('/internal/v1', createRealtimePublishRouter({ emitToUser: (...args) => calls.push(args) }));
  const server = http.createServer(app);
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => server.close());
  const token = (claims = {}) => new SignJWT({ typ: 'service', sub: 'ticket-service', aud: 'chat-service',
    scope: 'chat:realtime:publish', ...claims }).setProtectedHeader({ alg: 'RS256', kid: 'realtime-test' })
    .setIssuer('realtime-test-issuer').setExpirationTime('5m').sign(privateKey);
  const userId = '00112233-4455-6677-8899-aabbccddeeff';
  const payload = { ticketId: '11112233-4455-6677-8899-aabbccddeeff',
    eventId: '22222233-4455-6677-8899-aabbccddeeff', checkedInAt: '2026-11-24T12:30:00Z' };
  const body = { event: 'ticket:checked-in', payload };
  const request = async (jwt, data = body, user = userId) => {
    const headers = { 'Content-Type': 'application/json' };
    if (jwt) headers.Authorization = `Bearer ${await jwt}`;
    const response = await fetch(`http://127.0.0.1:${server.address().port}/internal/v1/realtime/users/${user}/events`,
      { method: 'POST', headers, body: JSON.stringify(data) });
    return { status: response.status, body: await response.json() };
  };
  assert.deepEqual(await request(token()), { status: 202, body: { accepted: true } });
  assert.deepEqual(calls, [[userId, body.event, payload]]);
  assert.equal((await request()).status, 401);
  assert.equal((await request(token({ sub: 'ai-service' }))).status, 403);
  assert.equal((await request(token({ scope: 'other' }))).status, 403);
  for (const [data, user] of [
    [{ ...body, event: 'unknown' }, userId], [body, 'bad-id'],
    [{ ...body, extra: 'field' }, userId], [{ ...body, payload: { ...payload, extra: 'field' } }, userId],
    [{ ...body, payload: { ...payload, ticketId: 'bad' } }, userId],
    [{ ...body, payload: { ...payload, checkedInAt: 'invalid' } }, userId],
    [{ ...body, payload: { ...payload, checkedInAt: '2026-02-30T12:30:00Z' } }, userId],
    [{ ...body, payload: { ...payload, eventId: null } }, userId],
    [{ ...body, payload: [] }, userId]
  ]) {
    const response = await request(token(), data, user);
    assert.equal(response.status, 422);
    assert.deepEqual(Object.keys(response.body).sort(), ['code', 'correlationId', 'details', 'message'].sort());
  }
  assert.deepEqual(calls, [[userId, body.event, payload]]);
  const second = { ...body, event: 'event:attendee-checked-in' };
  assert.equal((await request(token(), second)).status, 202);
  assert.deepEqual(calls[1], [userId, second.event, payload]);
});
