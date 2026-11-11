const assert = require('node:assert/strict');
const { EventEmitter, once } = require('node:events');
const http = require('node:http');
const test = require('node:test');
const { generateKeyPair, exportJWK, SignJWT } = require('jose');
const { io: connect } = require('socket.io-client');
const { Adapter } = require('socket.io-adapter');

test('presence handles delayed events, multiple tabs and periodic snapshot recovery', async t => {
  const { privateKey, publicKey } = await generateKeyPair('RS256');
  const jwk = { ...await exportJWK(publicKey), kid: 'presence-test', alg: 'RS256', use: 'sig' };
  const jwks = http.createServer((_req, res) => res.end(JSON.stringify({ keys: [jwk] })));
  await new Promise(resolve => jwks.listen(0, '127.0.0.1', resolve));
  t.after(() => jwks.close());
  process.env.AUTH_JWKS_URI = `http://127.0.0.1:${jwks.address().port}/jwks`;
  process.env.AUTH_ISSUER = 'presence-test-issuer';

  const active = new Map();
  let disconnectedRedisClients = 0;
  class FakeRedis extends EventEmitter {
    async connect() {}
    disconnect() { disconnectedRedisClients++; }
    async eval(script, keyCount, ...values) {
      const key = values[0];
      const args = values.slice(keyCount);
      const members = active.get(key) || new Set();
      if (script.includes('ZADD')) {
        const previous = members.size;
        members.add(args[2]);
        active.set(key, members);
        return previous;
      }
      if (script.includes("ZREM',")) {
        members.delete(args[0]);
        active.set(key, members);
        return members.size ? 0 : 1;
      }
      return 0;
    }
    async smembers() { return []; }
    async zcount(key) { return active.get(key)?.size || 0; }
    async get() { return null; }
  }
  let releaseOnline, onlineQueryStarted, onlineBlocked, resumeOnline;
  let gateAt = 2;
  function resetGate() {
    onlineBlocked = new Promise(resolve => { onlineQueryStarted = resolve; });
    resumeOnline = new Promise(resolve => { releaseOnline = resolve; });
  }
  resetGate();
  let targetQueries = 0;
  const database = { async query(_sql, params) {
    if (params[0] === 'observer-user') return { rows: [{ user_id: 'target-user' }] };
    if (params[0] !== 'target-user') return { rows: [] };
    targetQueries++;
    // The first query is the target's presence snapshot; the second is its online notification.
    if (targetQueries === gateAt) { onlineQueryStarted(); await resumeOnline; }
    return { rows: [{ user_id: 'observer-user' }] };
  } };
  const fakeModule = (name, exports) => {
    const id = require.resolve(name);
    const previous = require.cache[id];
    require.cache[id] = { id, filename: id, loaded: true, exports };
    t.after(() => { if (previous) require.cache[id] = previous; else delete require.cache[id]; });
  };
  fakeModule('ioredis', FakeRedis);
  fakeModule('@socket.io/redis-adapter', { createAdapter: () => Adapter });
  fakeModule('../src/config/dependencies', { database });
  const realtime = require('../src/realtime/realtime');
  const server = http.createServer();
  await realtime.startRealtime(server);
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(async () => { releaseOnline(); await realtime.stopRealtime(); if (server.listening) await new Promise(resolve => server.close(resolve)); });
  const token = userId => new SignJWT({ userId, typ: 'access' })
    .setProtectedHeader({ alg: 'RS256', kid: 'presence-test' })
    .setIssuer('presence-test-issuer').setExpirationTime('5m').sign(privateKey);
  const open = authToken => connect(`http://127.0.0.1:${server.address().port}`, {
    path: '/api/v1/chat/socket', transports: ['websocket'], auth: { token: authToken }, reconnection: false
  });
  const observer = open(await token('observer-user'));
  t.after(() => observer.disconnect());
  const initialSnapshot = once(observer, 'user:presence');
  await once(observer, 'connect');
  await initialSnapshot;
  const updates = [];
  observer.on('user:presence', payload => { if (payload.userId === 'target-user') updates.push(payload.online); });
  const target = open(await token('target-user'));
  t.after(() => target.disconnect());
  await once(target, 'connect');
  await Promise.race([onlineBlocked, new Promise((_, reject) => setTimeout(() => reject(new Error('online query did not start')), 3000))]);
  const offline = once(observer, 'user:presence');
  target.disconnect();
  assert.equal((await offline)[0].online, false);
  releaseOnline();
  await new Promise(resolve => setTimeout(resolve, 150));
  assert.deepEqual(updates, [false]);

  // A disconnects while B remains connected, after A's online query has started.
  targetQueries = 0; gateAt = 2; resetGate(); updates.length = 0;
  const tabA = open(await token('target-user')); t.after(() => tabA.disconnect());
  await once(tabA, 'connect');
  await onlineBlocked;
  const tabB = open(await token('target-user')); t.after(() => tabB.disconnect());
  await once(tabB, 'connect');
  await new Promise(resolve => setTimeout(resolve, 100));
  tabA.disconnect();
  await new Promise(resolve => setTimeout(resolve, 100));
  assert.equal(active.get('chat:presence:target-user')?.size, 1);
  const onlineForRemainingTab = once(observer, 'user:presence');
  releaseOnline();
  assert.equal((await onlineForRemainingTab)[0].online, true);
  assert.deepEqual(updates, [true]);

  // A delayed offline notification must not overwrite the reconnect from tab C.
  await new Promise(resolve => setTimeout(resolve, 100));
  gateAt = targetQueries + 1; resetGate(); updates.length = 0;
  tabB.disconnect();
  await onlineBlocked;
  const onlineAgain = once(observer, 'user:presence');
  const tabC = open(await token('target-user')); t.after(() => tabC.disconnect());
  await once(tabC, 'connect');
  assert.equal((await onlineAgain)[0].online, true);
  releaseOnline();
  await new Promise(resolve => setTimeout(resolve, 150));
  assert.deepEqual(updates, [true]);

  // If the client misses the transition, the periodic snapshot reports the current state.
  const snapshot = await Promise.race([
    once(observer, 'user:presence'),
    new Promise((_, reject) => setTimeout(() => reject(new Error('periodic snapshot did not arrive')), 23000))
  ]);
  assert.deepEqual(snapshot[0], { userId: 'target-user', online: true, lastSeenAt: null });

  // Shutdown must wait for in-flight presence work before closing Redis clients.
  gateAt = targetQueries + 1; resetGate();
  tabC.disconnect();
  await onlineBlocked;
  let stopped = false;
  const stopping = realtime.stopRealtime().then(() => { stopped = true; });
  await new Promise(resolve => setTimeout(resolve, 100));
  assert.equal(stopped, false);
  assert.equal(disconnectedRedisClients, 0);
  releaseOnline();
  await stopping;
  assert.equal(disconnectedRedisClients, 3);
});
