const assert = require('node:assert/strict');
const { EventEmitter, once } = require('node:events');
const http = require('node:http');
const test = require('node:test');
const { generateKeyPair, exportJWK, SignJWT } = require('jose');
const { io: connect } = require('socket.io-client');
const { Adapter } = require('socket.io-adapter');

test('an open socket reports token expiry and disconnects without affecting other sockets', async t => {
  const { privateKey, publicKey } = await generateKeyPair('RS256');
  const jwk = { ...await exportJWK(publicKey), kid: 'expiry-test', alg: 'RS256', use: 'sig' };
  const jwks = http.createServer((_req, res) => res.end(JSON.stringify({ keys: [jwk] })));
  await new Promise(resolve => jwks.listen(0, '127.0.0.1', resolve));
  t.after(() => jwks.close());
  process.env.AUTH_JWKS_URI = `http://127.0.0.1:${jwks.address().port}/jwks`;
  process.env.AUTH_ISSUER = 'expiry-test-issuer';

  const active = new Map();
  let heartbeatCalls = 0;
  class FakeRedis extends EventEmitter {
    async connect() {}
    disconnect() {}
    async eval(script, keyCount, ...values) {
      const key = values[0];
      const args = values.slice(keyCount);
      if (script.includes("ZADD")) {
        heartbeatCalls++;
        const member = args[2];
        const members = active.get(key) || new Set();
        const previous = members.size;
        members.add(member);
        active.set(key, members);
        return previous;
      }
      if (script.includes("ZREM")) {
        const members = active.get(key) || new Set();
        members.delete(args[0]);
        active.set(key, members);
        return members.size ? 0 : 1;
      }
      return 0;
    }
    async smembers() { return []; }
    async zcount() { return 0; }
    async get() { return null; }
  }
  const fakeModule = (name, exports) => {
    const id = require.resolve(name);
    const previous = require.cache[id];
    require.cache[id] = { id, filename: id, loaded: true, exports };
    t.after(() => { if (previous) require.cache[id] = previous; else delete require.cache[id]; });
  };
  fakeModule('ioredis', FakeRedis);
  fakeModule('@socket.io/redis-adapter', { createAdapter: () => Adapter });
  fakeModule('../src/config/dependencies', { database: { query: async sql => ({
    rows: sql.startsWith('SELECT user_id FROM conversation_participants')
      ? [{ user_id: 'expiring-user' }, { user_id: 'other-user' }] : []
  }) } });

  const realtime = require('../src/realtime/realtime');
  const server = http.createServer();
  await realtime.startRealtime(server);
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(async () => { await realtime.stopRealtime(); if (server.listening) await new Promise(resolve => server.close(resolve)); });
  const url = `http://127.0.0.1:${server.address().port}`;
  const makeToken = (userId, expiration) => new SignJWT({ userId, typ: 'access' })
    .setProtectedHeader({ alg: 'RS256', kid: 'expiry-test' })
    .setIssuer('expiry-test-issuer').setExpirationTime(expiration).sign(privateKey);
  const open = token => connect(url, { path: '/api/v1/chat/socket', transports: ['websocket'],
    auth: { token }, reconnection: false, timeout: 5000 });
  const longLived = open(await makeToken('other-user', '5m'));
  t.after(() => longLived.disconnect());
  await once(longLived, 'connect');
  const shortLived = open(await makeToken('expiring-user', Math.floor(Date.now() / 1000) + 3));
  t.after(() => shortLived.disconnect());
  await once(shortLived, 'connect');
  const events = [];
  shortLived.on('auth:error', payload => events.push(payload));
  await once(shortLived, 'disconnect');
  assert.deepEqual(events, [{ code: 'TOKEN_EXPIRED' }]);
  assert.equal(shortLived.connected, false);
  assert.equal(longLived.connected, true);
  assert.equal(active.get('chat:presence:expiring-user')?.size, 0);
  let expiredReceivedMessage = false;
  shortLived.on('message:new', () => { expiredReceivedMessage = true; });
  const messageForOtherUser = once(longLived, 'message:new');
  await realtime.emitConversation('example-conversation', 'message:new', { message: { id: 'example' } });
  assert.deepEqual((await messageForOtherUser)[0], { message: { id: 'example' } });
  const before = heartbeatCalls;
  shortLived.emit('presence:ping');
  await new Promise(resolve => setTimeout(resolve, 100));
  assert.equal(heartbeatCalls, before);
  assert.equal(expiredReceivedMessage, false);

  const alreadyExpired = open(await makeToken('expired-user', '1 second ago'));
  t.after(() => alreadyExpired.disconnect());
  const [error] = await once(alreadyExpired, 'connect_error');
  assert.equal(error.message, 'AUTHENTICATION_FAILED');
});
