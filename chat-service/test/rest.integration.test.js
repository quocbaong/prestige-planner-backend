// Uses a disposable, uniquely named schema in chat_db. CHAT_DB_PASSWORD must be configured.
const assert = require('node:assert/strict');
const http = require('node:http');
const path = require('node:path');
const { randomUUID } = require('node:crypto');
const test = require('node:test');
const { Client } = require('pg');
const { runner } = require('node-pg-migrate');
const { generateKeyPair, exportJWK, SignJWT } = require('jose');

test('REST core, moderation, idempotency, participant access and Marketplace failure', async t => {
  assert.ok(process.env.CHAT_DB_PASSWORD, 'Set CHAT_DB_PASSWORD for the integration database');
  const schema = `chat_test_${randomUUID().replace(/-/g, '')}`;
  const dbConfig = { host: process.env.CHAT_DB_HOST || '127.0.0.1', port: Number(process.env.CHAT_DB_PORT || 55432),
    database: process.env.CHAT_DB_NAME || 'chat_db', user: process.env.CHAT_DB_USER || 'chat_owner',
    password: process.env.CHAT_DB_PASSWORD, connectionTimeoutMillis: 3000 };
  const admin = new Client(dbConfig);
  await admin.connect();
  let appServer;
  let dependencyServer;
  let dependencies;
  let createdSchema = false;
  try {
    await admin.query(`CREATE SCHEMA "${schema}"`);
    createdSchema = true;
    await runner({ databaseUrl: dbConfig, dir: path.resolve(__dirname, '../migrations'), direction: 'up',
      migrationsTable: 'pgmigrations', schema, migrationsSchema: schema, count: Infinity,
      logger: { info() {}, warn() {}, error() {} } });
    const { privateKey, publicKey } = await generateKeyPair('RS256');
    const publicJwk = { ...await exportJWK(publicKey), kid: 'integration-key', alg: 'RS256', use: 'sig' };
    let marketplaceAvailable = true;
    let bookingUnlocked = false;
    dependencyServer = http.createServer((req, res) => {
      const url = new URL(req.url, 'http://127.0.0.1');
      res.setHeader('Content-Type', 'application/json');
      if (url.pathname === '/jwks') return res.end(JSON.stringify({ keys: [publicJwk] }));
      if (url.pathname !== '/api/v1/internal/marketplace/context-verify') { res.statusCode = 404; return res.end('{}'); }
      if (!marketplaceAvailable) { res.statusCode = 503; return res.end('{}'); }
      if (req.headers['x-service-token'] !== 'integration-secret') { res.statusCode = 401; return res.end('{}'); }
      const actor = url.searchParams.get('requesterId');
      if (!['organizer-1', 'vendor-1'].includes(actor)) { res.statusCode = 403; return res.end('{}'); }
      const type = url.searchParams.get('contextType');
      if (type === 'SERVICE' && actor !== 'organizer-1') { res.statusCode = 403; return res.end('{}'); }
      res.end(JSON.stringify({ organizerId: 'organizer-1', vendorId: 'vendor-1', title: 'Example',
        organizerName: 'Organizer', vendorName: 'Vendor', contactUnlocked: type === 'BOOKING' && bookingUnlocked }));
    });
    await new Promise(resolve => dependencyServer.listen(0, '127.0.0.1', resolve));
    const dependencyUrl = `http://127.0.0.1:${dependencyServer.address().port}`;
    process.env.AUTH_JWKS_URI = `${dependencyUrl}/jwks`;
    process.env.AUTH_ISSUER = 'integration-issuer';
    process.env.MARKETPLACE_INTERNAL_URL = dependencyUrl;
    process.env.CHAT_MARKETPLACE_INTERNAL_TOKEN = 'integration-secret';
    process.env.CHAT_DB_HOST = dbConfig.host;
    process.env.CHAT_DB_PORT = String(dbConfig.port);
    process.env.PGOPTIONS = `-c search_path=${schema}`;
    dependencies = require('../src/config/dependencies');
    appServer = http.createServer(require('../src/app'));
    await new Promise(resolve => appServer.listen(0, '127.0.0.1', resolve));
    const base = `http://127.0.0.1:${appServer.address().port}/api/v1/chat`;
    const token = (userId, role) => new SignJWT({ userId, role, typ: 'access' })
      .setProtectedHeader({ alg: 'RS256', kid: 'integration-key' }).setIssuer('integration-issuer')
      .setExpirationTime('5m').sign(privateKey);
    const organizer = await token('organizer-1', 'ORGANIZER');
    const vendor = await token('vendor-1', 'VENDOR');
    const outsider = await token('outsider', 'ORGANIZER');
    async function api(route, auth, method = 'GET', payload) {
      const response = await fetch(base + route, { method, headers: { Authorization: `Bearer ${auth}`,
        ...(payload ? { 'Content-Type': 'application/json' } : {}) }, ...(payload ? { body: JSON.stringify(payload) } : {}) });
      return { status: response.status, body: await response.json() };
    }
    const request = { contextType: 'SERVICE', contextId: 'service-1',
      initialMessage: { clientMessageId: 'initial-1', kind: 'TEXT', body: 'Gọi 0901234567' } };
    let result = await api('/conversations', organizer, 'POST', request);
    assert.equal(result.status, 201);
    assert.equal(result.body.warningCode, 'CONTACT_INFO_MASKED');
    assert.ok(!JSON.stringify(result.body).includes('0901234567'));
    const conversationId = result.body.id;
    result = await api('/conversations', organizer, 'POST', request);
    assert.equal(result.status, 200);
    assert.equal(result.body.id, conversationId);
    let rows = await admin.query(`SELECT body, original_body FROM "${schema}".messages WHERE conversation_id=$1`, [conversationId]);
    assert.equal(rows.rowCount, 1);
    assert.equal(rows.rows[0].original_body, request.initialMessage.body);
    assert.ok(!rows.rows[0].body.includes('0901234567'));
    assert.equal((await api(`/conversations/${conversationId}`, outsider)).status, 403);
    assert.equal((await api(`/conversations/${conversationId}`, vendor)).status, 200);
    const messages = await api(`/conversations/${conversationId}/messages?limit=1`, vendor);
    assert.equal(messages.status, 200);
    assert.equal(messages.body.messages.length, 1);
    assert.equal((await api('/unread-count', vendor)).body.unreadCount, 1);
    assert.equal((await api(`/conversations/${conversationId}/read`, vendor, 'POST', { seq: 1 })).status, 200);
    assert.equal((await api('/unread-count', vendor)).body.unreadCount, 0);
    assert.equal((await api(`/conversations/${conversationId}/participants/me`, vendor, 'PATCH', { pinned: true, muted: true })).status, 200);
    assert.equal((await api('/conversations?filter=pinned', vendor)).body.conversations.length, 1);
    for (const [clientMessageId, body] of [['message-2', 'test@example.com'], ['message-3', 'không qua sàn']]) {
      result = await api(`/conversations/${conversationId}/messages`, organizer, 'POST', { clientMessageId, kind: 'TEXT', body });
      assert.equal(result.status, 201);
      assert.equal(result.body.warningCode, 'CONTACT_INFO_MASKED');
    }
    rows = await admin.query(`SELECT source FROM "${schema}".message_reports WHERE conversation_id=$1`, [conversationId]);
    assert.equal(rows.rowCount, 1);
    assert.equal(rows.rows[0].source, 'AUTO_MODERATION');
    result = await api(`/conversations/${conversationId}/messages`, organizer, 'POST',
      { clientMessageId: 'message-3', kind: 'TEXT', body: 'không qua sàn' });
    assert.equal(result.status, 200);
    rows = await admin.query(`SELECT source FROM "${schema}".message_reports WHERE conversation_id=$1`, [conversationId]);
    assert.equal(rows.rowCount, 1, 'retry must not create another auto-moderation report');
    const page = await api(`/conversations/${conversationId}/messages?limit=1`, organizer);
    assert.equal(page.body.hasMore, true);
    const older = await api(`/conversations/${conversationId}/messages?limit=1&beforeSeq=${page.body.nextBeforeSeq}`, organizer);
    assert.notEqual(page.body.messages[0].id, older.body.messages[0].id);
    const sinceFirst = await api(`/conversations/${conversationId}/messages?sinceSeq=0&limit=2`, vendor);
    assert.equal(sinceFirst.status, 200);
    assert.deepEqual(sinceFirst.body.messages.map(message => message.seq), ['1', '2']);
    assert.equal(sinceFirst.body.hasMore, true);
    assert.equal(sinceFirst.body.nextSinceSeq, '2');
    const sinceSecond = await api(`/conversations/${conversationId}/messages?sinceSeq=${sinceFirst.body.nextSinceSeq}&limit=2`, vendor);
    assert.equal(sinceSecond.status, 200);
    assert.deepEqual(sinceSecond.body.messages.map(message => message.seq), ['3']);
    assert.equal(sinceSecond.body.hasMore, false);
    assert.equal(sinceSecond.body.nextSinceSeq, null);
    assert.equal((await api(`/conversations/${conversationId}/messages?sinceSeq=1&beforeSeq=3`, organizer)).status, 400);
    assert.equal((await api(`/conversations/${conversationId}/messages?sinceSeq=0`, outsider)).status, 403);
    assert.equal((await api(`/conversations/${conversationId}/messages?sinceSeq=0&limit=101`, vendor)).status, 400);
    assert.equal((await api(`/conversations/${conversationId}/messages/${page.body.messages[0].id}`, organizer, 'DELETE')).status, 404);
    const conflicting = await api('/conversations', organizer, 'POST', { contextType: 'BOOKING', contextId: 'booking-1', initialMessage: request.initialMessage });
    assert.equal(conflicting.status, 409);
    rows = await admin.query(`SELECT id FROM "${schema}".conversations WHERE context_type='BOOKING' AND context_id='booking-1'`);
    assert.equal(rows.rowCount, 0, 'failed initial message must roll back conversation creation');
    const booking = await api('/conversations', organizer, 'POST', { contextType: 'BOOKING', contextId: 'booking-1' });
    assert.equal(booking.status, 201);
    result = await api(`/conversations/${booking.body.id}/messages`, organizer, 'POST',
      { clientMessageId: 'booking-1', kind: 'TEXT', body: '0901234567' });
    assert.equal(result.status, 201);
    assert.equal(result.body.warningCode, 'CONTACT_INFO_MASKED');
    bookingUnlocked = true;
    result = await api(`/conversations/${booking.body.id}/messages`, organizer, 'POST',
      { clientMessageId: 'booking-unlocked', kind: 'TEXT', body: '0901234567' });
    assert.equal(result.status, 201);
    assert.equal(result.body.message.body, '0901234567');
    const history = await api(`/conversations/${booking.body.id}/messages`, organizer);
    assert.ok(!history.body.messages.find(message => message.client_message_id === 'booking-1').body.includes('0901234567'),
      'historical masked messages must remain masked after deposit verification');
    const concurrentPayload = { clientMessageId: 'concurrent-1', kind: 'TEXT', body: 'hello' };
    const concurrent = await Promise.all([
      api(`/conversations/${booking.body.id}/messages`, organizer, 'POST', concurrentPayload),
      api(`/conversations/${booking.body.id}/messages`, organizer, 'POST', concurrentPayload)
    ]);
    assert.deepEqual(concurrent.map(x => x.status).sort(), [200, 201]);
    rows = await admin.query(`SELECT id FROM "${schema}".messages WHERE sender_id='organizer-1' AND client_message_id='concurrent-1'`);
    assert.equal(rows.rowCount, 1);
    marketplaceAvailable = false;
    result = await api(`/conversations/${booking.body.id}/messages`, organizer, 'POST',
      { clientMessageId: 'booking-2', kind: 'TEXT', body: '0901234567' });
    assert.equal(result.status, 201);
    assert.equal(result.body.warningCode, 'CONTACT_INFO_MASKED');
    assert.equal((await api('/conversations', organizer, 'POST', { contextType: 'SERVICE', contextId: 'another' })).status, 503);
  } finally {
    if (appServer) await new Promise(resolve => appServer.close(resolve));
    if (dependencyServer) await new Promise(resolve => dependencyServer.close(resolve));
    if (dependencies) await dependencies.closeDependencies();
    if (createdSchema && /^chat_test_[a-f0-9]{32}$/.test(schema)) await admin.query(`DROP SCHEMA "${schema}" CASCADE`);
    await admin.end();
  }
});
