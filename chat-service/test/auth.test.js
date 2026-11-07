const assert = require('node:assert/strict');
const http = require('node:http');
const test = require('node:test');
const { generateKeyPair, exportJWK, SignJWT } = require('jose');

function get(server, token) {
  return new Promise((resolve, reject) => {
    const req = http.get({ hostname: '127.0.0.1', port: server.address().port,
      path: '/api/v1/chat/health', headers: token ? { Authorization: `Bearer ${token}` } : {} }, res => {
      res.resume();
      res.on('end', () => resolve(res.statusCode));
    });
    req.on('error', reject);
  });
}

test('JWKS verifies valid JWT and rejects invalid or expired JWT', async t => {
  const { privateKey, publicKey } = await generateKeyPair('RS256');
  const publicJwk = { ...await exportJWK(publicKey), kid: 'test-key', alg: 'RS256', use: 'sig' };
  const jwksServer = http.createServer((_req, res) => res.end(JSON.stringify({ keys: [publicJwk] })));
  await new Promise(resolve => jwksServer.listen(0, '127.0.0.1', resolve));
  t.after(() => jwksServer.close());
  process.env.AUTH_JWKS_URI = `http://127.0.0.1:${jwksServer.address().port}/jwks`;
  process.env.AUTH_ISSUER = 'test-issuer';
  const dependencyPath = require.resolve('../src/config/dependencies');
  require.cache[dependencyPath] = { id: dependencyPath, filename: dependencyPath, loaded: true,
    exports: { readiness: async () => ({ status: 'UP' }) } };
  const server = http.createServer(require('../src/app'));
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => server.close());
  const makeToken = expiry => new SignJWT({ sub: 'user-1' }).setProtectedHeader({ alg: 'RS256', kid: 'test-key' })
    .setIssuer('test-issuer').setExpirationTime(expiry).sign(privateKey);
  assert.equal(await get(server, await makeToken('5m')), 200);
  assert.equal(await get(server, await makeToken('1 second ago')), 401);
  assert.equal(await get(server, 'invalid-token'), 401);
});
