// Optional integration test: CHAT_TEST_REAL_REDIS=1 and Redis settings must be provided.
const assert = require('node:assert/strict');
const { once } = require('node:events');
const { randomUUID } = require('node:crypto');
const http = require('node:http');
const test = require('node:test');
const Redis = require('ioredis');
const { generateKeyPair, exportJWK, SignJWT } = require('jose');
const { io: connect } = require('socket.io-client');

test('presence follows the remaining tab across two server instances using Redis', {
  skip: process.env.CHAT_TEST_REAL_REDIS !== '1'
}, async t => {
  const { privateKey, publicKey } = await generateKeyPair('RS256');
  const jwk = { ...await exportJWK(publicKey), kid: 'presence-redis-test', alg: 'RS256', use: 'sig' };
  const jwks = http.createServer((_req, res) => res.end(JSON.stringify({ keys: [jwk] })));
  await new Promise(resolve => jwks.listen(0, '127.0.0.1', resolve));
  t.after(() => jwks.close());
  process.env.AUTH_JWKS_URI = `http://127.0.0.1:${jwks.address().port}/jwks`;
  process.env.AUTH_ISSUER = 'presence-redis-test';
  const suffix = randomUUID();
  const target = `target-${suffix}`;
  const observerId = `observer-${suffix}`;
  let release, started;
  const blocked = new Promise(resolve => { started = resolve; });
  const gate = new Promise(resolve => { release = resolve; });
  let targetQueries = 0;
  const database = { async query(_sql, params) {
    if (params[0] === observerId) return { rows: [{ user_id: target }] };
    if (params[0] !== target) return { rows: [] };
    if (++targetQueries === 2) { started(); await gate; }
    return { rows: [{ user_id: observerId }] };
  } };
  const dependencyPath = require.resolve('../src/config/dependencies');
  const oldDependency = require.cache[dependencyPath];
  require.cache[dependencyPath] = { id: dependencyPath, filename: dependencyPath, loaded: true, exports: { database } };
  t.after(() => { if (oldDependency) require.cache[dependencyPath] = oldDependency; else delete require.cache[dependencyPath]; });
  const loggerPath = require.resolve('../src/observability/logger');
  const originalLogger = require(loggerPath);
  const oldLogger = require.cache[loggerPath];
  const realtimeErrors = [];
  require.cache[loggerPath] = { id: loggerPath, filename: loggerPath, loaded: true, exports: {
    log(level, event, details) {
      if (event === 'realtime.error') realtimeErrors.push(details.error);
      originalLogger.log(level, event, details);
    }
  } };
  t.after(() => { require.cache[loggerPath] = oldLogger; });
  const modulePath = require.resolve('../src/realtime/realtime');
  delete require.cache[modulePath];
  const first = require(modulePath);
  delete require.cache[modulePath];
  const second = require(modulePath);
  const a = http.createServer(), b = http.createServer();
  await first.startRealtime(a); await second.startRealtime(b);
  await Promise.all([new Promise(resolve => a.listen(0, '127.0.0.1', resolve)),
    new Promise(resolve => b.listen(0, '127.0.0.1', resolve))]);
  const redisConfig = require('../src/config/environment').redis;
  const check = new Redis(redisConfig);
  await check.connect();
  const clients = [];
  t.after(async () => {
    release();
    for (const client of clients) client.disconnect();
    await first.stopRealtime(); await second.stopRealtime();
    await check.del(`chat:presence:${target}`, `chat:presence:${observerId}`,
      `chat:last-seen:${target}`, `chat:last-seen:${observerId}`);
    await check.srem('chat:presence:users', target, observerId);
    check.disconnect();
    assert.deepEqual(realtimeErrors, [], 'Realtime must not report errors during the test or shutdown');
  });
  const token = id => new SignJWT({ userId: id, typ: 'access' })
    .setProtectedHeader({ alg: 'RS256', kid: 'presence-redis-test' })
    .setIssuer('presence-redis-test').setExpirationTime('5m').sign(privateKey);
  const open = (server, accessToken) => {
    const client = connect(`http://127.0.0.1:${server.address().port}`, {
      path: '/api/v1/chat/socket', transports: ['websocket'], auth: { token: accessToken }, reconnection: false
    });
    clients.push(client);
    return client;
  };
  const viewer = open(b, await token(observerId));
  const initial = once(viewer, 'user:presence');
  await once(viewer, 'connect'); await initial;
  const tabA = open(a, await token(target)); await once(tabA, 'connect');
  await Promise.race([blocked, new Promise((_, reject) => setTimeout(() => reject(new Error('online query did not start')), 5000))]);
  const tabB = open(b, await token(target)); await once(tabB, 'connect');
  async function waitCount(expected) {
    for (let i = 0; i < 100; i++) {
      if (await check.zcount(`chat:presence:${target}`, Date.now() + 1, '+inf') === expected) return;
      await new Promise(resolve => setTimeout(resolve, 25));
    }
    throw new Error(`Expected ${expected} active connections`);
  }
  await waitCount(2);
  tabA.disconnect(); await waitCount(1);
  const received = once(viewer, 'user:presence');
  release();
  const [state] = await Promise.race([received,
    new Promise((_, reject) => setTimeout(() => reject(new Error('presence event not delivered')), 5000))]);
  assert.deepEqual(state, { userId: target, online: true, lastSeenAt: null });
});
