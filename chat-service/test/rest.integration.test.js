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
    let bookingStatus = 'REQUESTED';
    let bookingCancelledAt = null;
    let eventEndDate = null;
    let orderAvailable = true;
    let confirmedTicket = false;
    let publishedEvent = true;
    const attendeeId = randomUUID();
    const organizerId = randomUUID();
    const eventIds = Array.from({ length: 7 }, () => randomUUID());
    dependencyServer = http.createServer((req, res) => {
      const url = new URL(req.url, 'http://127.0.0.1');
      res.setHeader('Content-Type', 'application/json');
      if (url.pathname === '/jwks') return res.end(JSON.stringify({ keys: [publicJwk] }));
      const eventMatch = url.pathname.match(/^\/api\/v1\/internal\/events\/([^/]+)\/ownership$/);
      if (eventMatch) return res.end(JSON.stringify({ eventId: eventMatch[1], organizerId, title: 'Event', endDate: eventEndDate, status: publishedEvent ? 'PUBLISHED' : 'DRAFT', isApproved: true }));
      if (url.pathname.startsWith('/api/v1/internal/orders/events/')) {
        if (!orderAvailable) { res.statusCode = 503; return res.end('{}'); }
        return res.end(JSON.stringify({ hasConfirmedTicket: confirmedTicket, registrationCode: confirmedTicket ? 'ORDER-1' : null }));
      }
      if (url.pathname !== '/api/v1/internal/marketplace/context-verify') { res.statusCode = 404; return res.end('{}'); }
      if (!marketplaceAvailable) { res.statusCode = 503; return res.end('{}'); }
      if (req.headers['x-service-token'] !== 'integration-secret') { res.statusCode = 401; return res.end('{}'); }
      const actor = url.searchParams.get('requesterId');
      if (!['organizer-1', 'vendor-1'].includes(actor)) { res.statusCode = 403; return res.end('{}'); }
      const type = url.searchParams.get('contextType');
      if (type === 'SERVICE' && actor !== 'organizer-1') { res.statusCode = 403; return res.end('{}'); }
      if (type === 'RFP' && actor === 'organizer-1' && url.searchParams.get('counterpartId') !== 'vendor-1') { res.statusCode = 403; return res.end('{}'); }
      res.end(JSON.stringify({ organizerId: 'organizer-1', vendorId: 'vendor-1', title: 'Example',
        organizerName: 'Organizer', vendorName: 'Vendor', bookingStatus, cancelledAt: bookingCancelledAt,
        contactUnlocked: type === 'BOOKING' && bookingUnlocked }));
    });
    await new Promise(resolve => dependencyServer.listen(0, '127.0.0.1', resolve));
    const dependencyUrl = `http://127.0.0.1:${dependencyServer.address().port}`;
    process.env.AUTH_JWKS_URI = `${dependencyUrl}/jwks`;
    process.env.AUTH_ISSUER = 'integration-issuer';
    process.env.MARKETPLACE_INTERNAL_URL = dependencyUrl;
    process.env.CHAT_MARKETPLACE_INTERNAL_TOKEN = 'integration-secret';
    process.env.EVENT_SERVICE_URL = dependencyUrl;
    process.env.ORDER_SERVICE_URL = dependencyUrl;
    process.env.EVENT_COMPATIBILITY_TOKEN = 'integration-secret';
    process.env.TICKET_COMPATIBILITY_TOKEN = 'integration-secret';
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
    const adminToken = await token('admin-1', 'ADMIN');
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
    const vendorList = (await api('/conversations?filter=pinned', vendor)).body.conversations;
    assert.equal(vendorList.length, 1);
    assert.equal(vendorList[0].vendor_id, 'vendor-1');
    assert.equal(vendorList[0].organizer_id, 'organizer-1');
    assert.deepEqual(vendorList[0].participants.map(p => p.user_id), ['organizer-1', 'vendor-1']);
    assert.equal(vendorList[0].participants.find(p => p.user_id === 'vendor-1').role, 'VENDOR');
    assert.ok(vendorList[0].pinned_at);
    const organizerList = (await api('/conversations', organizer)).body.conversations;
    assert.equal(organizerList[0].pinned_at, null, 'pin is specific to the caller');
    assert.deepEqual(organizerList[0].participants, vendorList[0].participants);
    assert.equal((await api('/conversations', outsider)).body.conversations.length, 0);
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
    const messageEvents = await admin.query(`SELECT payload FROM "${schema}".outbox_events
      WHERE event_type='MessageReceived' AND payload->'payload'->>'messageId'=$1`, [rows.rows[0].id]);
    assert.equal(messageEvents.rowCount, 1, 'idempotent retry must not create a duplicate message event');
    const bookingEvents = await admin.query(`SELECT payload FROM "${schema}".outbox_events
      WHERE event_type='MessageReceived' AND aggregate_id=$1`, [booking.body.id]);
    assert.ok(bookingEvents.rowCount >= 2);
    assert.ok(bookingEvents.rows.every(row => !JSON.stringify(row.payload).includes('0901234567')),
      'outbox events must not contain contact information even after booking unlocks');
    marketplaceAvailable = false;
    result = await api(`/conversations/${booking.body.id}/messages`, organizer, 'POST',
      { clientMessageId: 'booking-2', kind: 'TEXT', body: '0901234567' });
    assert.equal(result.status, 201);
    assert.equal(result.body.warningCode, 'CONTACT_INFO_MASKED');
    assert.equal((await api('/conversations', organizer, 'POST', { contextType: 'SERVICE', contextId: 'another' })).status, 503);
    const attendee = await token(attendeeId, 'ATTENDEE');
    const eventOrganizer = await token(organizerId, 'ORGANIZER');
    const eventPayload = { contextType: 'EVENT', contextId: eventIds[0], topic: 'TICKET_INFO' };
    publishedEvent = false;
    assert.equal((await api('/conversations', attendee, 'POST', eventPayload)).status, 403);
    publishedEvent = true;
    orderAvailable = false;
    assert.equal((await api('/conversations', attendee, 'POST', eventPayload)).status, 503);
    orderAvailable = true;
    const eventConversation = await api('/conversations', attendee, 'POST', eventPayload);
    assert.equal(eventConversation.status, 201);
    const eventConversationId = eventConversation.body.id;
    const repeated = await Promise.all([api('/conversations', attendee, 'POST', eventPayload), api('/conversations', attendee, 'POST', eventPayload)]);
    assert.deepEqual(repeated.map(result => result.body.id), [eventConversationId, eventConversationId]);
    assert.equal((await api('/conversations', eventOrganizer, 'POST', eventPayload)).status, 403);
    const sendEvent = (auth, clientMessageId, body = 'hello') => api(`/conversations/${eventConversationId}/messages`, auth, 'POST',
      { clientMessageId, kind: 'TEXT', body });
    assert.equal((await sendEvent(eventOrganizer, 'organizer-before')).status, 403);
    for (let i = 1; i <= 3; i++) assert.equal((await sendEvent(attendee, `attendee-${i}`)).status, 201);
    assert.equal((await sendEvent(attendee, 'attendee-4')).status, 429);
    assert.equal((await sendEvent(eventOrganizer, 'organizer-reply')).status, 201);
    assert.equal((await sendEvent(attendee, 'attendee-4', '0901234567')).body.warningCode, 'CONTACT_INFO_MASKED');
    assert.equal((await api('/conversations?filter=open', eventOrganizer)).body.conversations.length, 1);
    assert.equal((await api('/conversations?filter=pre_sale', eventOrganizer)).body.conversations.length, 1);
    assert.equal((await api(`/conversations/${eventConversationId}/handling-status`, eventOrganizer, 'PATCH', { handlingStatus: 'RESOLVED' })).status, 200);
    assert.equal((await api(`/conversations/${eventConversationId}/handling-status`, attendee, 'PATCH', { handlingStatus: 'OPEN' })).status, 403);
    await admin.query(`UPDATE "${schema}".conversations SET stage='CLOSED',previous_stage='INQUIRY',closed_at=NOW() WHERE id=$1`, [eventConversationId]);
    assert.equal((await api('/conversations', attendee, 'POST', eventPayload)).status, 200);
    rows = await admin.query(`SELECT stage,closed_at FROM "${schema}".conversations WHERE id=$1`, [eventConversationId]);
    assert.equal(rows.rows[0].stage, 'INQUIRY');
    assert.equal(rows.rows[0].closed_at, null);
    assert.equal((await sendEvent(eventOrganizer, 'organizer-after-reopen')).status, 403);
    assert.equal((await sendEvent(attendee, 'attendee-after-reopen')).status, 201);
    assert.equal((await sendEvent(eventOrganizer, 'organizer-after-reopen')).status, 201);
    await admin.query(`UPDATE "${schema}".conversations SET stage='CLOSED',previous_stage='INQUIRY',closed_at=NOW() WHERE id=$1`, [eventConversationId]);
    assert.equal((await sendEvent(eventOrganizer, 'organizer-closed')).status, 409);
    assert.equal((await sendEvent(attendee, 'attendee-reopens-by-message')).status, 201);
    assert.equal((await sendEvent(eventOrganizer, 'organizer-followup')).status, 201);
    for (const contextId of eventIds.slice(1, 5)) {
      assert.equal((await api('/conversations', attendee, 'POST', { ...eventPayload, contextId })).status, 201);
    }
    assert.equal((await api('/conversations', attendee, 'POST', { ...eventPayload, contextId: eventIds[5] })).status, 429);
    await admin.query(`UPDATE "${schema}".conversations SET created_at =
      (((NOW() AT TIME ZONE 'Asia/Ho_Chi_Minh')::date - 1)::timestamp AT TIME ZONE 'Asia/Ho_Chi_Minh')
      WHERE id=$1`, [eventConversationId]);
    assert.equal((await api('/conversations', attendee, 'POST', { ...eventPayload, contextId: eventIds[5] })).status, 201);
    confirmedTicket = true;
    const purchasedConversation = await api('/conversations', attendee, 'POST', { ...eventPayload, contextId: eventIds[6] });
    assert.equal(purchasedConversation.status, 201);
    const purchasedDetails = await api(`/conversations/${purchasedConversation.body.id}`, attendee);
    assert.equal(purchasedDetails.body.participants.find(p => p.user_id === attendeeId).registration_code, 'ORDER-1');
    const purchasedMessage = await api(`/conversations/${purchasedConversation.body.id}/messages`, attendee, 'POST',
      { clientMessageId: 'holder-contact', kind: 'TEXT', body: '0901234567' });
    assert.equal(purchasedMessage.body.warningCode, 'CONTACT_INFO_MASKED');
    const { processOrderEvent, startOrderEvents, stopOrderEvents, orderEventsReady } = require('../src/integration/orderEvents');
    const purchase = { eventId: randomUUID(), eventType: 'registration.confirmed', payload: { event: { id: eventIds[0] }, attendee: { id: attendeeId } } };
    orderAvailable = false;
    await assert.rejects(processOrderEvent(purchase), error => error.code === 'ORDER_UNAVAILABLE');
    rows = await admin.query(`SELECT id FROM "${schema}".inbox_events WHERE event_id=$1`, [purchase.eventId]);
    assert.equal(rows.rowCount, 0, 'failed processing must not commit inbox event');
    orderAvailable = true;
    if (process.env.CHAT_TEST_KAFKA_BROKERS) {
      const { Kafka } = require('kafkajs');
      const brokers = process.env.CHAT_TEST_KAFKA_BROKERS.split(',');
      const kafka = new Kafka({ clientId: 'chat-phase4a-integration-test', brokers });
      const adminKafka = kafka.admin();
      const producer = kafka.producer();
      const suffix = randomUUID();
      const topic = `chat-phase4a-test-${suffix}`;
      const group = `chat-phase4a-test-${suffix}`;
      process.env.KAFKA_BROKERS = brokers.join(',');
      process.env.ORDER_EVENTS_TOPIC = topic;
      process.env.CHAT_ORDER_EVENTS_GROUP = group;
      await adminKafka.connect();
      try {
        await adminKafka.createTopics({ topics: [{ topic, numPartitions: 1, replicationFactor: 1 }], waitForLeaders: true });
        await producer.connect();
        await startOrderEvents();
        const deadline = Date.now() + 15000;
        while (!orderEventsReady() && Date.now() < deadline) await new Promise(resolve => setTimeout(resolve, 100));
        assert.ok(orderEventsReady(), 'Kafka consumer did not join its group');
        await producer.send({ topic, messages: [{ value: JSON.stringify(purchase) }] });
        let processed = false;
        while (!processed && Date.now() < deadline) {
          const inbox = await admin.query(`SELECT 1 FROM "${schema}".inbox_events WHERE event_id=$1`, [purchase.eventId]);
          processed = inbox.rowCount > 0;
          if (!processed) await new Promise(resolve => setTimeout(resolve, 100));
        }
        assert.ok(processed, 'Kafka event was not processed');
      } finally {
        await stopOrderEvents();
        await producer.disconnect();
        await adminKafka.deleteGroups([group]).catch(() => {});
        await adminKafka.deleteTopics({ topics: [topic] });
        await adminKafka.disconnect();
      }
    } else {
      await processOrderEvent(purchase);
    }
    await processOrderEvent(purchase);
    rows = await admin.query(`SELECT participant_badge FROM "${schema}".conversation_participants WHERE conversation_id=$1 AND user_id=$2`, [eventConversationId, attendeeId]);
    assert.equal(rows.rows[0].participant_badge, 'TICKET_HOLDER');
    rows = await admin.query(`SELECT id FROM "${schema}".messages WHERE conversation_id=$1 AND kind='SYSTEM'`, [eventConversationId]);
    assert.equal(rows.rowCount, 1);
    assert.equal((await api('/conversations?filter=ticket_holder', eventOrganizer)).body.conversations.length, 2);
    const eventList = (await api('/conversations?filter=ticket_holder', eventOrganizer)).body.conversations;
    const upgradedAttendee = eventList.find(item => item.id === eventConversationId).participants.find(p => p.user_id === attendeeId);
    assert.equal(upgradedAttendee.participant_badge, 'TICKET_HOLDER');
    assert.equal(upgradedAttendee.registration_code, 'ORDER-1');
    let tracker = await admin.query(`SELECT status FROM "${schema}".vendor_sla_trackers WHERE conversation_id=$1`, [conversationId]);
    assert.equal(tracker.rows[0].status, 'PENDING', 'masked inquiry must create an SLA tracker');
    result = await api(`/conversations/${conversationId}/messages`, vendor, 'POST',
      { clientMessageId: 'sla-on-time', kind: 'TEXT', body: 'Hello' });
    assert.equal(result.status, 201);
    tracker = await admin.query(`SELECT status FROM "${schema}".vendor_sla_trackers WHERE conversation_id=$1`, [conversationId]);
    assert.equal(tracker.rows[0].status, 'WITHIN_SLA');
    assert.equal((await api('/vendors/vendor-1/sla-metrics', organizer)).body.vendorResponseRate, 100);
    assert.equal((await api(`/admin/conversations/${conversationId}/sla/cancel-spam`, organizer, 'POST')).status, 403);
    assert.equal((await api(`/admin/conversations/${conversationId}/sla/cancel-spam`, adminToken, 'POST')).status, 200);
    tracker = await admin.query(`SELECT status FROM "${schema}".vendor_sla_trackers WHERE conversation_id=$1`, [conversationId]);
    assert.equal(tracker.rows[0].status, 'CANCELLED_SPAM');
    assert.equal((await api('/vendors/vendor-1/sla-metrics', organizer)).body.vendorResponseRate, 100);
    await admin.query(`UPDATE "${schema}".vendor_sla_trackers SET first_inquiry_at=NOW()-INTERVAL '25 hours',
      deadline_at=NOW()-INTERVAL '1 hour' WHERE conversation_id=$1`, [booking.body.id]);
    const worker = require('../src/integration/vendorSlaWorker');
    await worker.sweepExpired({ runOnce: true });
    tracker = await admin.query(`SELECT status FROM "${schema}".vendor_sla_trackers WHERE conversation_id=$1`, [booking.body.id]);
    assert.equal(tracker.rows[0].status, 'EXPIRED_UNANSWERED');
    result = await api(`/conversations/${booking.body.id}/messages`, vendor, 'POST',
      { clientMessageId: 'sla-late', kind: 'TEXT', body: 'Late reply' });
    assert.equal(result.status, 201);
    tracker = await admin.query(`SELECT status FROM "${schema}".vendor_sla_trackers WHERE conversation_id=$1`, [booking.body.id]);
    assert.equal(tracker.rows[0].status, 'RESPONDED_LATE');
    assert.equal((await api('/vendors/vendor-1/sla-metrics', organizer)).body.vendorResponseRate, 0);

    const slaClient = await dependencies.database.connect();
    try {
      await slaClient.query('BEGIN');
      const { recordMetrics } = require('../src/domain/vendorSla');
      const vendorId = 'window-test-vendor';
      for (let i = 0; i < 12; i++) {
        const id = randomUUID();
        await slaClient.query(`INSERT INTO conversations (id,context_type,context_id,stage,initiator_id,vendor_id,organizer_id,pair_key)
          VALUES ($1,'SERVICE',$2::text,'INQUIRY','organizer',$3,'organizer',$2::text)`, [id, `window-${id}`, vendorId]);
        await slaClient.query(`INSERT INTO vendor_sla_trackers
          (conversation_id,vendor_id,organizer_id,first_inquiry_at,deadline_at,status,response_seconds)
          VALUES ($1,$2,'organizer',NOW()-($3 * INTERVAL '1 day'),NOW(),$4,60)`,
        [id, vendorId, i < 3 ? i + 1 : i + 30, i < 5 ? 'WITHIN_SLA' : 'RESPONDED_LATE']);
      }
      let metric = await recordMetrics(slaClient, vendorId);
      assert.equal(metric.responseRate, 50, 'three recent and seven older inquiries should be selected');
      await slaClient.query(`UPDATE vendor_sla_trackers SET first_inquiry_at=NOW()-INTERVAL '1 day'
        WHERE vendor_id=$1`, [vendorId]);
      metric = await recordMetrics(slaClient, vendorId);
      assert.ok(Math.abs(metric.responseRate - 100 * 5 / 12) < 0.000001, 'all twelve recent inquiries should be selected');
      const outbox = await slaClient.query(`SELECT count(*)::int AS count FROM outbox_events WHERE aggregate_id=$1`, [vendorId]);
      assert.equal(outbox.rows[0].count, 2);
    } finally { await slaClient.query('ROLLBACK'); slaClient.release(); }

    marketplaceAvailable = true;
    const oldConversation = await api('/conversations', organizer, 'POST', {
      contextType: 'SERVICE', contextId: 'before-sla-activation',
      initialMessage: { clientMessageId: 'pre-activation', kind: 'TEXT', body: 'Old inquiry' }
    });
    assert.equal(oldConversation.status, 201);
    // Simulate a message written by the old service before 4B activation.
    await admin.query(`DELETE FROM "${schema}".vendor_sla_trackers WHERE conversation_id=$1`, [oldConversation.body.id]);
    await worker.verifyVendorSlaSchema();
    result = await api(`/conversations/${oldConversation.body.id}/messages`, organizer, 'POST',
      { clientMessageId: 'after-activation-old-conversation', kind: 'TEXT', body: 'Follow up' });
    assert.equal(result.status, 201);
    tracker = await admin.query(`SELECT status FROM "${schema}".vendor_sla_trackers WHERE conversation_id=$1`, [oldConversation.body.id]);
    assert.equal(tracker.rowCount, 0, 'conversation with pre-activation messages must not gain a tracker');
    const newConversation = await api('/conversations', organizer, 'POST', {
      contextType: 'SERVICE', contextId: 'after-sla-activation',
      initialMessage: { clientMessageId: 'post-activation', kind: 'TEXT', body: 'New inquiry' }
    });
    assert.equal(newConversation.status, 201);
    tracker = await admin.query(`SELECT status FROM "${schema}".vendor_sla_trackers WHERE conversation_id=$1`, [newConversation.body.id]);
    assert.equal(tracker.rows[0].status, 'PENDING');
    const messageRow = await admin.query(`SELECT id,original_body FROM "${schema}".messages WHERE conversation_id=$1 ORDER BY seq LIMIT 1`, [conversationId]);
    const messageId = messageRow.rows[0].id;
    assert.equal((await api(`/admin/messages/${messageId}/redact`, organizer, 'POST', { reason: 'Test reason for moderation' })).status, 403);
    assert.equal((await api(`/admin/messages/${messageId}/redact`, adminToken, 'POST', { reason: 'short' })).status, 400);
    assert.equal((await api(`/admin/messages/${messageId}/redact`, adminToken, 'POST', { reason: 'Test reason for moderation' })).status, 200);
    const redacted = await admin.query(`SELECT body,original_body,moderation_status FROM "${schema}".messages WHERE id=$1`, [messageId]);
    assert.equal(redacted.rows[0].moderation_status, 'REDACTED');
    assert.equal(redacted.rows[0].original_body, messageRow.rows[0].original_body);
    assert.ok(!redacted.rows[0].body.includes('0901234567'));
    assert.equal((await api(`/admin/messages/${messageId}/redact`, adminToken, 'POST', { reason: 'Test reason for moderation' })).status, 409);
    const audit = await admin.query(`SELECT metadata FROM "${schema}".chat_audit_logs WHERE target_id=$1 AND action='MESSAGE_REDACTED'`, [messageId]);
    assert.equal(audit.rows[0].metadata.reason, 'Test reason for moderation');
    const { sweepInquiryLifecycle } = require('../src/integration/lifecycleWorker');
    await admin.query(`UPDATE "${schema}".conversations SET last_message_at=NOW()-INTERVAL '15 days',is_disputed=true WHERE id=$1`, [newConversation.body.id]);
    await sweepInquiryLifecycle();
    rows = await admin.query(`SELECT stage FROM "${schema}".conversations WHERE id=$1`, [newConversation.body.id]);
    assert.equal(rows.rows[0].stage, 'INQUIRY');
    await admin.query(`UPDATE "${schema}".conversations SET is_disputed=false WHERE id=$1`, [newConversation.body.id]);
    await sweepInquiryLifecycle();
    rows = await admin.query(`SELECT stage,previous_stage FROM "${schema}".conversations WHERE id=$1`, [newConversation.body.id]);
    assert.equal(rows.rows[0].stage, 'CLOSED');
    assert.equal(rows.rows[0].previous_stage, 'INQUIRY');
    assert.equal((await api(`/conversations/${newConversation.body.id}/messages`, vendor, 'POST',
      { clientMessageId: 'reopen-inquiry', kind: 'TEXT', body: 'Follow up' })).status, 201);
    rows = await admin.query(`SELECT stage,closed_at FROM "${schema}".conversations WHERE id=$1`, [newConversation.body.id]);
    assert.equal(rows.rows[0].stage, 'INQUIRY');
    assert.equal(rows.rows[0].closed_at, null);
    await admin.query(`UPDATE "${schema}".conversations SET stage='CLOSED',previous_stage='INQUIRY',closed_at=NOW()-INTERVAL '31 days' WHERE id=$1`, [newConversation.body.id]);
    await sweepInquiryLifecycle();
    rows = await admin.query(`SELECT stage,archived_at FROM "${schema}".conversations WHERE id=$1`, [newConversation.body.id]);
    assert.equal(rows.rows[0].stage, 'ARCHIVED');
    assert.ok(rows.rows[0].archived_at);
    assert.equal((await api(`/conversations/${newConversation.body.id}/messages`, vendor, 'POST',
      { clientMessageId: 'archived-inquiry', kind: 'TEXT', body: 'Blocked' })).status, 409);
    const { sweepDatedLifecycle } = require('../src/integration/lifecycleWorker');
    eventEndDate = new Date(Date.now() + 30 * 86400000).toISOString();
    await sweepDatedLifecycle();
    rows = await admin.query(`SELECT updated_at::text,archive_after_at::text FROM "${schema}".conversations WHERE id=$1`, [eventConversationId]);
    const unchanged = rows.rows[0];
    await sweepDatedLifecycle();
    rows = await admin.query(`SELECT updated_at::text,archive_after_at::text FROM "${schema}".conversations WHERE id=$1`, [eventConversationId]);
    assert.deepEqual(rows.rows[0], unchanged, 'unchanged lifecycle state must not update the conversation');
    eventEndDate = new Date(Date.now() + 31 * 86400000).toISOString();
    await sweepDatedLifecycle();
    rows = await admin.query(`SELECT archive_after_at::text FROM "${schema}".conversations WHERE id=$1`, [eventConversationId]);
    assert.notEqual(rows.rows[0].archive_after_at, unchanged.archive_after_at, 'changed event end date must update archive deadline');
    bookingStatus = 'CANCELLED';
    bookingCancelledAt = new Date(Date.now() - 15 * 86400000).toISOString();
    eventEndDate = new Date(Date.now() - 8 * 86400000).toISOString();
    await sweepDatedLifecycle();
    rows = await admin.query(`SELECT stage FROM "${schema}".conversations WHERE id=$1`, [booking.body.id]);
    assert.equal(rows.rows[0].stage, 'ARCHIVED');
    rows = await admin.query(`SELECT stage FROM "${schema}".conversations WHERE id=$1`, [eventConversationId]);
    assert.equal(rows.rows[0].stage, 'ARCHIVED');
    publishedEvent = false;
    const archivedEvent = await api('/conversations', attendee, 'POST', eventPayload);
    assert.equal(archivedEvent.status, 200);
    assert.equal(archivedEvent.body.id, eventConversationId);
    assert.equal((await api(`/conversations/${eventConversationId}/messages`, attendee)).status, 200);
    publishedEvent = true;
    const archivedWithMessage = await api('/conversations', attendee, 'POST', { ...eventPayload,
      initialMessage: { clientMessageId: 'archived-event-initial', kind: 'TEXT', body: 'New message' } });
    assert.equal(archivedWithMessage.status, 409);
    assert.equal(archivedWithMessage.body.code, 'CONVERSATION_ARCHIVED');
    const rejected = await sendEvent(attendee, 'archived-event-new-message');
    assert.equal(rejected.status, 409);
    assert.equal(rejected.body.code, 'CONVERSATION_ARCHIVED');
    const retry = await sendEvent(attendee, 'attendee-after-reopen');
    assert.equal(retry.status, 200, 'retrying an existing message must not create a new message');
    rows = await admin.query(`SELECT count(*)::int AS count FROM "${schema}".messages WHERE sender_id=$1 AND client_message_id='attendee-after-reopen'`, [attendeeId]);
    assert.equal(rows.rows[0].count, 1);

    const { publishPending } = require('../src/integration/outboxPublisher');
    await admin.query(`DELETE FROM "${schema}".outbox_events`);
    const outboxId = randomUUID();
    await admin.query(`INSERT INTO "${schema}".outbox_events (id,aggregate_type,aggregate_id,event_type,payload)
      VALUES ($1,'CONVERSATION','test','MessageReceived','{}')`, [outboxId]);
    const failingProducer = { connect: async () => {}, send: async () => { throw new Error('Kafka unavailable'); } };
    await assert.rejects(publishPending({ runOnce: true, producer: failingProducer }), /Kafka unavailable/);
    rows = await admin.query(`SELECT status,retry_count FROM "${schema}".outbox_events WHERE id=$1`, [outboxId]);
    assert.equal(rows.rows[0].status, 'PENDING');
    assert.equal(rows.rows[0].retry_count, 1);
    let releaseSend, enteredSend;
    const entered = new Promise(resolve => { enteredSend = resolve; });
    const release = new Promise(resolve => { releaseSend = resolve; });
    let sends = 0;
    const producer1 = { connect: async () => {}, send: async () => { sends++; enteredSend(); await release; } };
    const producer2 = { connect: async () => {}, send: async () => { sends++; } };
    const firstPublish = publishPending({ runOnce: true, producer: producer1 });
    await entered;
    try { await publishPending({ runOnce: true, producer: producer2 }); }
    finally { releaseSend(); await firstPublish; }
    assert.equal(sends, 1, 'another instance must skip the locked event');
    rows = await admin.query(`SELECT status,retry_count FROM "${schema}".outbox_events WHERE id=$1`, [outboxId]);
    assert.equal(rows.rows[0].status, 'PUBLISHED');
    assert.equal(rows.rows[0].retry_count, 1);
    if (process.env.CHAT_TEST_KAFKA_BROKERS) {
      const { Kafka } = require('kafkajs');
      const kafka = new Kafka({ clientId: 'chat-outbox-acceptance', brokers: process.env.CHAT_TEST_KAFKA_BROKERS.split(',') });
      const adminKafka = kafka.admin();
      const producer = kafka.producer();
      const group = `chat-outbox-test-${randomUUID()}`;
      const consumer = kafka.consumer({ groupId: group });
      const topic = `chat-outbox-test-${randomUUID()}`;
      const previousTopic = process.env.CHAT_EVENTS_TOPIC;
      await adminKafka.connect();
      try {
        await adminKafka.createTopics({ topics: [{ topic, numPartitions: 1, replicationFactor: 1 }], waitForLeaders: true });
        await consumer.connect();
        await consumer.subscribe({ topic, fromBeginning: true });
        let received;
        const message = new Promise(resolve => { received = resolve; });
        await consumer.run({ eachMessage: async ({ message: item }) => received(JSON.parse(item.value.toString())) });
        const eventId = randomUUID();
        const payload = { eventId, eventType: 'MessageReceived', payload: { body: 'safe message' } };
        await admin.query(`INSERT INTO "${schema}".outbox_events(id,aggregate_type,aggregate_id,event_type,payload)
          VALUES ($1,'CONVERSATION','kafka-test','MessageReceived',$2::jsonb)`, [eventId, JSON.stringify(payload)]);
        process.env.CHAT_EVENTS_TOPIC = topic;
        await publishPending({ runOnce: true, producer });
        let timeout;
        try {
          const observed = await Promise.race([message, new Promise((_, reject) => {
            timeout = setTimeout(() => reject(new Error('Kafka test did not receive outbox event')), 15000);
          })]);
          assert.deepEqual(observed, payload);
        } finally { clearTimeout(timeout); }
        rows = await admin.query(`SELECT status FROM "${schema}".outbox_events WHERE id=$1`, [eventId]);
        assert.equal(rows.rows[0].status, 'PUBLISHED');
      } finally {
        if (previousTopic === undefined) delete process.env.CHAT_EVENTS_TOPIC; else process.env.CHAT_EVENTS_TOPIC = previousTopic;
        await consumer.disconnect().catch(() => {});
        await producer.disconnect().catch(() => {});
        if (group) await adminKafka.deleteGroups([group]).catch(() => {});
        await adminKafka.deleteTopics({ topics: [topic] }).catch(() => {});
        await adminKafka.disconnect();
      }
    }

    // RFP (2026-11-28): the vendor opens it from the service request, the organizer from a proposal
    // naming that vendor -> both land in the same conversation. Last, so no list/count above moves.
    const rfpByVendor = await api('/conversations', vendor, 'POST', { contextType: 'RFP', contextId: 'request-1',
      initialMessage: { clientMessageId: 'rfp-1', kind: 'TEXT', body: 'Chào anh, tôi muốn tư vấn' } });
    assert.equal(rfpByVendor.status, 201);
    const rfpByOrganizer = await api('/conversations', organizer, 'POST', { contextType: 'RFP', contextId: 'request-1', counterpartId: 'vendor-1' });
    assert.equal(rfpByOrganizer.status, 200);
    assert.equal(rfpByOrganizer.body.id, rfpByVendor.body.id);
    assert.equal((await api('/conversations', organizer, 'POST', { contextType: 'RFP', contextId: 'request-1' })).status, 403);
    assert.equal((await api('/conversations', organizer, 'POST', { contextType: 'SERVICE', contextId: 'service-1', counterpartId: 'vendor-1' })).status, 400);
    const rfpRow = await admin.query(`SELECT context_type, stage FROM "${schema}".conversations WHERE id=$1`, [rfpByVendor.body.id]);
    assert.deepEqual(rfpRow.rows[0], { context_type: 'RFP', stage: 'INQUIRY' });
  } finally {
    if (appServer) await new Promise(resolve => appServer.close(resolve));
    if (dependencyServer) await new Promise(resolve => dependencyServer.close(resolve));
    if (dependencies) await dependencies.closeDependencies();
    if (createdSchema && /^chat_test_[a-f0-9]{32}$/.test(schema)) await admin.query(`DROP SCHEMA "${schema}" CASCADE`);
    await admin.end();
  }
});
