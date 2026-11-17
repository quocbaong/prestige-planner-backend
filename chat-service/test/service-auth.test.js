const assert = require('node:assert/strict');
const http = require('node:http');
const test = require('node:test');
const express = require('express');
const { generateKeyPair, exportJWK, SignJWT } = require('jose');

test('service JWT verifies identity, audience, type and expiration', async t => {
  const { privateKey, publicKey } = await generateKeyPair('RS256');
  const key = { ...await exportJWK(publicKey), kid: 'service-test', alg: 'RS256', use: 'sig' };
  const jwks = http.createServer((_req, res) => res.end(JSON.stringify({ keys: [key] })));
  await new Promise(resolve => jwks.listen(0, '127.0.0.1', resolve));
  t.after(() => jwks.close());
  process.env.AUTH_JWKS_URI = `http://127.0.0.1:${jwks.address().port}/jwks`;
  process.env.AUTH_ISSUER = 'service-test-issuer';
  const { requireServiceJwt } = require('../src/middleware/serviceAuth');
  const app = express();
  app.use(requireServiceJwt({ audience: 'chat-service', allowedSubjects: ['ai-service'] }));
  app.use((_req, res) => res.sendStatus(200));
  const server = http.createServer(app);
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => server.close());
  const token = (claims = {}, expiry = '5m') => new SignJWT({ typ: 'service', sub: 'ai-service', aud: 'chat-service', ...claims })
    .setProtectedHeader({ alg: 'RS256', kid: 'service-test' }).setIssuer('service-test-issuer').setExpirationTime(expiry).sign(privateKey);
  const request = async headers => {
    const res = await fetch(`http://127.0.0.1:${server.address().port}/`, { headers });
    if (res.status !== 200) assert.deepEqual(Object.keys(await res.json()).sort(), ['code', 'details', 'message'].sort());
    return res.status;
  };
  const bearer = async jwt => request({ Authorization: `Bearer ${await jwt}` });
  assert.equal(await bearer(token()), 200);
  assert.equal(await bearer(token({ aud: 'other' })), 401);
  assert.equal(await bearer(token({ aud: ['chat-service', 'other'] })), 401);
  assert.equal(await bearer(token({ sub: 'other' })), 403);
  assert.equal(await bearer(token({ typ: 'access' })), 401);
  assert.equal(await bearer(token({}, '1 second ago')), 401);
  assert.equal(await request({}), 401);
  assert.equal(await request({ 'X-Service-Token': 'legacy' }), 401);
});
