const assert = require('node:assert/strict');
const http = require('node:http');
const { randomUUID } = require('node:crypto');
const test = require('node:test');
const { generateKeyPair, exportJWK, SignJWT } = require('jose');
const {
  isValidTimezone,
  isWithinScheduleWindow,
  isAutoAwayActive,
  validateAutoAwayInput,
  validateQuickReplyInput,
} = require('../src/domain/productivity');

test('productivity domain: overnight schedule window, timezone validation, and PII rejection at save time', () => {
  const fail = (status, code, message) => {
    const err = new Error(message);
    err.status = status;
    err.code = code;
    return err;
  };

  assert.equal(isValidTimezone('Asia/Ho_Chi_Minh'), true);
  assert.equal(isValidTimezone('UTC'), true);
  assert.equal(isValidTimezone('Invalid/Timezone_Name'), false);

  // Overnight window: 22:00 -> 07:30 in Asia/Ho_Chi_Minh (UTC+7)
  // 14:59 UTC = 21:59 ICT -> outside window
  assert.equal(
    isWithinScheduleWindow('22:00', '07:30', 'Asia/Ho_Chi_Minh', new Date('2026-11-10T14:59:00Z')),
    false
  );
  // 15:00 UTC = 22:00 ICT -> inside window
  assert.equal(
    isWithinScheduleWindow('22:00', '07:30', 'Asia/Ho_Chi_Minh', new Date('2026-11-10T15:00:00Z')),
    true
  );
  // 18:30 UTC = 01:30 ICT next day -> inside window
  assert.equal(
    isWithinScheduleWindow('22:00', '07:30', 'Asia/Ho_Chi_Minh', new Date('2026-11-10T18:30:00Z')),
    true
  );
  // 00:29 UTC = 07:29 ICT -> inside window
  assert.equal(
    isWithinScheduleWindow('22:00', '07:30', 'Asia/Ho_Chi_Minh', new Date('2026-11-10T00:29:00Z')),
    true
  );
  // 00:30 UTC = 07:30 ICT -> outside window (end is exclusive)
  assert.equal(
    isWithinScheduleWindow('22:00', '07:30', 'Asia/Ho_Chi_Minh', new Date('2026-11-10T00:30:00Z')),
    false
  );

  // Same-day window: 12:00 -> 13:30 ICT (05:00 -> 06:30 UTC)
  assert.equal(
    isWithinScheduleWindow('12:00', '13:30', 'Asia/Ho_Chi_Minh', new Date('2026-11-10T05:30:00Z')),
    true
  );
  assert.equal(
    isWithinScheduleWindow('12:00', '13:30', 'Asia/Ho_Chi_Minh', new Date('2026-11-10T06:30:00Z')),
    false
  );

  // schedule_enabled = false ignores schedule window when manual toggle is false
  assert.equal(
    isAutoAwayActive(
      {
        enabled: false,
        schedule_enabled: false,
        start_time: '22:00',
        end_time: '07:30',
        timezone: 'Asia/Ho_Chi_Minh',
      },
      new Date('2026-11-10T16:00:00Z')
    ),
    false
  );

  // Rejects startTime === endTime when scheduleEnabled is true
  assert.throws(
    () =>
      validateAutoAwayInput(
        {
          enabled: false,
          scheduleEnabled: true,
          startTime: '22:00',
          endTime: '22:00',
          timezone: 'Asia/Ho_Chi_Minh',
          messageBody: 'Hiện chúng tôi đang bận.',
        },
        'VENDOR',
        fail
      ),
    err => err.status === 400 && err.code === 'INVALID_SCHEDULE_WINDOW'
  );

  // Rejects invalid timezone
  assert.throws(
    () =>
      validateAutoAwayInput(
        {
          enabled: true,
          scheduleEnabled: false,
          startTime: '22:00',
          endTime: '07:30',
          timezone: 'Not/A_Timezone',
          messageBody: 'Hiện chúng tôi đang bận.',
        },
        'VENDOR',
        fail
      ),
    err => err.status === 400 && err.code === 'INVALID_TIMEZONE'
  );

  // Rejects non-boolean enabled or scheduleEnabled (e.g. string "false")
  for (const invalidPayload of [
    { enabled: 'false', scheduleEnabled: false, messageBody: 'Đang bận.' },
    { enabled: false, scheduleEnabled: 'false', messageBody: 'Đang bận.' },
    { enabled: 0, scheduleEnabled: false, messageBody: 'Đang bận.' },
  ]) {
    assert.throws(
      () => validateAutoAwayInput(invalidPayload, 'VENDOR', fail),
      err => err.status === 400 && err.code === 'INVALID_REQUEST'
    );
  }

  // Rejects phone, email, and external URLs in auto-away messageBody
  for (const forbiddenBody of [
    'Đang vắng mặt, gọi gấp 0901234567 nhé',
    'Liên hệ qua email vendor@example.com',
    'Nhắn qua zalo.me/vendor123',
    'Đặt trực tiếp tại https://external-vendor.com/booking',
    'Liên hệ @https://evil.com',
    'Nhấp vào @bit.ly/abc',
    'Trang ngoài sàn prestigeplanner.vn.evil.uk',
  ]) {
    assert.throws(
      () =>
        validateAutoAwayInput(
          {
            enabled: true,
            scheduleEnabled: false,
            messageBody: forbiddenBody,
          },
          'VENDOR',
          fail
        ),
      err => err.status === 400 && err.code === 'CONTACT_INFO_NOT_ALLOWED',
      forbiddenBody
    );
  }

  // Allows internal platform URL in auto-away messageBody
  const validWithInternalLink = validateAutoAwayInput(
    {
      enabled: true,
      scheduleEnabled: false,
      messageBody:
        'Cảm ơn bạn! Bạn có thể xem thêm các gói dịch vụ tại https://prestigeplanner.vn/marketplace/services/srv-1 trong lúc chờ phản hồi.',
    },
    'VENDOR',
    fail
  );
  assert.equal(validWithInternalLink.enabled, true);

  // Normalizes leading slash on quick reply shortcut
  const qr = validateQuickReplyInput(
    { shortcut: '/BaoGia_2026', title: 'Báo giá 2026', body: 'Nội dung báo giá chuẩn.' },
    fail
  );
  assert.equal(qr.shortcut, 'baogia_2026');
});

test('REST & domain integration: Quick Replies lifecycle, Auto-away cooldown (AND policy), SLA, PRE_SALE, unread, retry & concurrency', async t => {
  const { privateKey, publicKey } = await generateKeyPair('RS256');
  const publicJwk = { ...(await exportJWK(publicKey)), kid: 'chat-qr-key', alg: 'RS256', use: 'sig' };
  const jwksServer = http.createServer((_req, res) => {
    res.setHeader('Content-Type', 'application/json');
    res.end(JSON.stringify({ keys: [publicJwk] }));
  });
  await new Promise(resolve => jwksServer.listen(0, '127.0.0.1', resolve));
  t.after(() => jwksServer.close());

  process.env.AUTH_JWKS_URI = `http://127.0.0.1:${jwksServer.address().port}/jwks`;
  process.env.AUTH_ISSUER = 'chat-qr-issuer';

  const serviceConvId = randomUUID();
  const eventConvId = randomUUID();
  const organizerId = randomUUID();
  const vendorId = randomUUID();
  const attendeeId = randomUUID();

  // In-memory relational state for deterministic transaction & lock simulation
  const quickReplies = new Map(); // id -> row
  const autoAwaySettings = new Map(); // user_id -> row
  const conversations = new Map([
    [
      serviceConvId,
      {
        id: serviceConvId,
        type: 'HUMAN_CHAT', // NOT NULL DEFAULT 'HUMAN_CHAT' in the real table
        context_type: 'SERVICE',
        context_id: 'srv-audio-1',
        stage: 'INQUIRY',
        handling_status: null,
        title: 'Âm thanh Ánh sáng Sân khấu',
        vendor_id: vendorId,
        organizer_id: organizerId,
        last_message_seq: 0,
        last_message_at: null,
        last_message_preview: null,
        event_reply_after_seq: 0,
        sla_tracking_eligible: true,
      },
    ],
    [
      eventConvId,
      {
        id: eventConvId,
        type: 'HUMAN_CHAT', // NOT NULL DEFAULT 'HUMAN_CHAT' in the real table
        context_type: 'EVENT',
        context_id: randomUUID(),
        stage: 'INQUIRY',
        handling_status: 'OPEN',
        title: ' Đại nhạc hội Mùa Thu',
        vendor_id: null,
        organizer_id: organizerId,
        last_message_seq: 0,
        last_message_at: null,
        last_message_preview: null,
        event_reply_after_seq: 0,
        sla_tracking_eligible: false,
      },
    ],
  ]);

  const participants = new Map([
    [
      `${serviceConvId}:${organizerId}`,
      {
        conversation_id: serviceConvId,
        user_id: organizerId,
        role: 'ORGANIZER',
        participant_badge: null,
        last_read_seq: 0,
        left_at: null,
      },
    ],
    [
      `${serviceConvId}:${vendorId}`,
      {
        conversation_id: serviceConvId,
        user_id: vendorId,
        role: 'VENDOR',
        participant_badge: null,
        last_read_seq: 0,
        left_at: null,
      },
    ],
    [
      `${eventConvId}:${attendeeId}`,
      {
        conversation_id: eventConvId,
        user_id: attendeeId,
        role: 'ATTENDEE',
        participant_badge: 'PRE_SALE',
        last_read_seq: 0,
        left_at: null,
      },
    ],
    [
      `${eventConvId}:${organizerId}`,
      {
        conversation_id: eventConvId,
        user_id: organizerId,
        role: 'ORGANIZER',
        participant_badge: null,
        last_read_seq: 0,
        left_at: null,
      },
    ],
  ]);

  const messages = []; // ordered list of message rows
  const slaTrackers = new Map(); // conversation_id -> row

  // Mutex per conversation to faithfully model PostgreSQL `SELECT ... FROM conversations WHERE id=$1 FOR UPDATE`
  const convLocks = new Map();
  async function acquireConvLock(convId) {
    while (convLocks.get(convId)) {
      await convLocks.get(convId);
    }
    let releaseFn;
    const promise = new Promise(resolve => {
      releaseFn = resolve;
    });
    convLocks.set(convId, promise);
    return () => {
      convLocks.delete(convId);
      releaseFn();
    };
  }

  function createQueryHandler(txState = { releaseLock: null }) {
    return async (sql, params = []) => {
      const normalized = sql.replace(/\s+/g, ' ').trim();

      if (normalized === 'BEGIN') return { rowCount: 1, rows: [] };
      if (normalized === 'COMMIT' || normalized === 'ROLLBACK') {
        if (txState.releaseLock) {
          const rel = txState.releaseLock;
          txState.releaseLock = null;
          rel();
        }
        return { rowCount: 1, rows: [] };
      }
      if (normalized.startsWith('SELECT pg_advisory_xact_lock')) {
        return { rowCount: 1, rows: [] };
      }

      // Quick Replies queries
      if (normalized.startsWith('SELECT id, user_id, role, shortcut, title, body, sort_order, created_at, updated_at FROM chat_quick_replies WHERE user_id = $1')) {
        const [uid] = params;
        const rows = [...quickReplies.values()]
          .filter(r => r.user_id === uid)
          .sort((a, b) => a.sort_order - b.sort_order || a.created_at.localeCompare(b.created_at));
        return { rowCount: rows.length, rows };
      }
      if (normalized.startsWith('SELECT count(*)::int AS count FROM chat_quick_replies WHERE user_id = $1')) {
        const [uid] = params;
        const count = [...quickReplies.values()].filter(r => r.user_id === uid).length;
        return { rowCount: 1, rows: [{ count }] };
      }
      if (normalized.startsWith('INSERT INTO chat_quick_replies')) {
        const [id, user_id, role, shortcut, title, body, sort_order] = params;
        const duplicate = [...quickReplies.values()].find(
          r => r.user_id === user_id && r.shortcut === shortcut
        );
        if (duplicate) {
          if (normalized.includes('ON CONFLICT (user_id, shortcut) DO NOTHING')) {
            return { rowCount: 0, rows: [] };
          }
          const err = new Error(' duplicate key value violates unique constraint ');
          err.code = '23505';
          throw err;
        }
        const nowIso = new Date().toISOString();
        const row = { id, user_id, role, shortcut, title, body, sort_order, created_at: nowIso, updated_at: nowIso };
        quickReplies.set(id, row);
        return { rowCount: 1, rows: [row] };
      }
      if (normalized.startsWith('UPDATE chat_quick_replies SET shortcut = $3')) {
        const [id, user_id, shortcut, title, body, sort_order] = params;
        const existing = quickReplies.get(id);
        if (!existing || existing.user_id !== user_id) return { rowCount: 0, rows: [] };
        const conflict = [...quickReplies.values()].find(
          r => r.user_id === user_id && r.shortcut === shortcut && r.id !== id
        );
        if (conflict) {
          const err = new Error('duplicate shortcut');
          err.code = '23505';
          throw err;
        }
        const updated = {
          ...existing,
          shortcut,
          title,
          body,
          sort_order,
          updated_at: new Date().toISOString(),
        };
        quickReplies.set(id, updated);
        return { rowCount: 1, rows: [updated] };
      }
      if (normalized.startsWith('DELETE FROM chat_quick_replies WHERE id = $1 AND user_id = $2')) {
        const [id, user_id] = params;
        const existing = quickReplies.get(id);
        if (!existing || existing.user_id !== user_id) return { rowCount: 0, rows: [] };
        quickReplies.delete(id);
        return { rowCount: 1, rows: [{ id }] };
      }

      // Auto-away settings queries
      if (normalized.startsWith('SELECT user_id, role, enabled, schedule_enabled, start_time, end_time, timezone, message_body, updated_at FROM chat_auto_away_settings WHERE user_id = $1')) {
        const [uid] = params;
        const row = autoAwaySettings.get(uid);
        return { rowCount: row ? 1 : 0, rows: row ? [row] : [] };
      }
      if (normalized.startsWith('INSERT INTO chat_auto_away_settings')) {
        const [user_id, role, enabled, schedule_enabled, start_time, end_time, timezone, message_body] = params;
        const row = {
          user_id,
          role,
          enabled,
          schedule_enabled,
          start_time,
          end_time,
          timezone,
          message_body,
          updated_at: new Date().toISOString(),
        };
        autoAwaySettings.set(user_id, row);
        return { rowCount: 1, rows: [row] };
      }
      if (normalized.includes('FROM chat_auto_away_settings s JOIN conversation_participants p')) {
        const [cid, uid] = params;
        const part = participants.get(`${cid}:${uid}`);
        const setting = autoAwaySettings.get(uid);
        if (!part || part.left_at !== null || !setting) return { rowCount: 0, rows: [] };
        return { rowCount: 1, rows: [setting] };
      }

      // Conversation & participant lookups
      if (normalized.includes('FROM conversations c JOIN conversation_participants p')) {
        const [cid, uid] = params;
        const conv = conversations.get(cid);
        const part = participants.get(`${cid}:${uid}`);
        if (!conv || !part || part.left_at !== null) return { rowCount: 0, rows: [] };
        return {
          rowCount: 1,
          rows: [
            {
              ...conv,
              participant_role: part.role,
              participant_badge: part.participant_badge,
              last_read_seq: part.last_read_seq,
              muted: false,
              pinned_at: null,
            },
          ],
        };
      }
      if (normalized.includes('FROM user_blocks b')) {
        return { rowCount: 0, rows: [] };
      }
      if (normalized.includes('FROM messages WHERE sender_id=$1 AND client_message_id=$2')) {
        const [senderId, clientMessageId] = params;
        const found = messages.find(m => m.sender_id === senderId && m.client_message_id === clientMessageId);
        return { rowCount: found ? 1 : 0, rows: found ? [found] : [] };
      }
      if (normalized.includes('FROM messages WHERE conversation_id=$1 AND client_message_id=$2 LIMIT 1')) {
        const [cid, clientMessageId] = params;
        const found = messages.find(m => m.conversation_id === cid && m.client_message_id === clientMessageId);
        return { rowCount: found ? 1 : 0, rows: found ? [found] : [] };
      }
      if (normalized.startsWith('SELECT stage, context_type, event_reply_after_seq FROM conversations WHERE id=$1 FOR UPDATE')) {
        const [cid] = params;
        if (!txState.releaseLock) {
          txState.releaseLock = await acquireConvLock(cid);
        }
        const conv = conversations.get(cid);
        return {
          rowCount: 1,
          rows: [{ stage: conv.stage, context_type: conv.context_type, event_reply_after_seq: conv.event_reply_after_seq }],
        };
      }
      if (normalized.startsWith("SELECT 1 FROM messages WHERE conversation_id=$1 AND sender_role='ATTENDEE'")) {
        const [cid, afterSeq] = params;
        const found = messages.some(
          m =>
            m.conversation_id === cid &&
            m.sender_role === 'ATTENDEE' &&
            m.kind !== 'AUTO_AWAY' &&
            m.seq > Number(afterSeq)
        );
        return { rowCount: found ? 1 : 0, rows: found ? [{ '?column?': 1 }] : [] };
      }
      if (normalized.startsWith('SELECT participant_badge FROM conversation_participants WHERE conversation_id=$1')) {
        const [cid, uid] = params;
        const part = participants.get(`${cid}:${uid}`);
        return { rowCount: part ? 1 : 0, rows: part ? [{ participant_badge: part.participant_badge }] : [] };
      }
      if (normalized.includes("WHERE conversation_id=$1 AND sender_role='ATTENDEE' AND kind <> 'AUTO_AWAY' AND seq > COALESCE")) {
        const [cid] = params;
        const maxOrgRealSeq = messages
          .filter(m => m.conversation_id === cid && m.sender_role === 'ORGANIZER' && m.kind !== 'AUTO_AWAY')
          .reduce((max, m) => Math.max(max, m.seq), 0);
        const count = messages.filter(
          m =>
            m.conversation_id === cid &&
            m.sender_role === 'ATTENDEE' &&
            m.kind !== 'AUTO_AWAY' &&
            m.seq > maxOrgRealSeq
        ).length;
        return { rowCount: 1, rows: [{ count }] };
      }
      if (normalized.startsWith('UPDATE conversations SET last_message_seq = last_message_seq + 1')) {
        const [cid, previewText, maybeUnlock, participantRole, kind] = params;
        const conv = conversations.get(cid);
        conv.last_message_seq += 1;
        conv.last_message_at = new Date().toISOString();
        conv.last_message_preview = String(previewText || '').slice(0, 255);
        if (params.length >= 5) {
          if (maybeUnlock && conv.context_type === 'BOOKING' && ['INQUIRY', 'NEGOTIATION'].includes(conv.stage)) {
            conv.stage = 'BOOKED';
          }
          if (conv.context_type === 'EVENT') {
            if (participantRole === 'ATTENDEE') conv.handling_status = 'OPEN';
            else if (participantRole === 'ORGANIZER' && kind !== 'AUTO_AWAY') conv.handling_status = 'ANSWERED';
          }
        }
        return { rowCount: 1, rows: [{ last_message_seq: conv.last_message_seq }] };
      }
      if (normalized.startsWith('INSERT INTO messages')) {
        let row;
        if (normalized.includes("'AUTO_AWAY'")) {
          const [id, conversation_id, seq, sender_id, sender_role, client_message_id, body, payload, original_body, moderation_status] = params;
          row = {
            id,
            conversation_id,
            seq,
            sender_id,
            sender_role,
            client_message_id,
            kind: 'AUTO_AWAY',
            body,
            payload: payload ? JSON.parse(payload) : null,
            original_body,
            moderation_status,
            created_at: new Date().toISOString(),
          };
        } else {
          const [id, conversation_id, seq, sender_id, sender_role, client_message_id, kind, body, payload, original_body, moderation_status] = params;
          row = {
            id,
            conversation_id,
            seq,
            sender_id,
            sender_role,
            client_message_id,
            kind,
            body,
            payload: payload ? JSON.parse(payload) : null,
            original_body,
            moderation_status,
            created_at: new Date().toISOString(),
          };
        }
        messages.push(row);
        return { rowCount: 1, rows: [row] };
      }
      if (normalized.startsWith('INSERT INTO outbox_events')) {
        return { rowCount: 1, rows: [] };
      }
      if (normalized.startsWith('INSERT INTO vendor_sla_trackers')) {
        const [cid, vid, oid] = params;
        if (!slaTrackers.has(cid)) {
          slaTrackers.set(cid, {
            conversation_id: cid,
            vendor_id: vid,
            organizer_id: oid,
            first_inquiry_at: new Date().toISOString(),
            first_response_at: null,
            response_seconds: null,
            status: 'PENDING',
          });
        }
        return { rowCount: 1, rows: [] };
      }
      if (normalized.startsWith('UPDATE vendor_sla_trackers SET first_response_at')) {
        const [cid] = params;
        const tracker = slaTrackers.get(cid);
        if (!tracker || !['PENDING', 'EXPIRED_UNANSWERED'].includes(tracker.status)) {
          return { rowCount: 0, rows: [] };
        }
        tracker.first_response_at = new Date().toISOString();
        tracker.response_seconds = 15;
        tracker.status = 'WITHIN_SLA';
        return { rowCount: 1, rows: [{ vendor_id: tracker.vendor_id }] };
      }
      if (normalized.includes('FROM vendor_sla_trackers') || normalized.includes('INTO vendor_sla_metrics')) {
        return { rowCount: 1, rows: [{ response_rate: 100, avg_response_minutes: 1 }] };
      }
      if (normalized.includes("MAX(seq) FILTER (WHERE kind <> 'AUTO_AWAY') AS last_real_seq")) {
        const [cid, senderId] = params;
        const senderMsgs = messages.filter(m => m.conversation_id === cid && m.sender_id === senderId);
        const realMsgs = senderMsgs.filter(m => m.kind !== 'AUTO_AWAY');
        const autoMsgs = senderMsgs.filter(m => m.kind === 'AUTO_AWAY');
        const lastRealSeq = realMsgs.length ? Math.max(...realMsgs.map(m => m.seq)) : null;
        const lastAutoSeq = autoMsgs.length ? Math.max(...autoMsgs.map(m => m.seq)) : null;
        const lastAutoAt = autoMsgs.length ? autoMsgs[autoMsgs.length - 1].created_at : null;
        return {
          rowCount: 1,
          rows: [{ last_real_seq: lastRealSeq, last_auto_seq: lastAutoSeq, last_auto_at: lastAutoAt }],
        };
      }
      if (normalized.includes('count(DISTINCT m.conversation_id)::int AS conversation_count FROM messages m')) {
        const [uid] = params;
        let count = 0;
        const convSet = new Set();
        for (const m of messages) {
          const part = participants.get(`${m.conversation_id}:${uid}`);
          if (part && part.left_at === null && m.seq > part.last_read_seq && m.sender_id !== uid) {
            count += 1;
            convSet.add(m.conversation_id);
          }
        }
        return { rowCount: 1, rows: [{ count, conversation_count: convSet.size }] };
      }
      if (normalized.startsWith('UPDATE conversation_participants p SET last_read_seq = GREATEST')) {
        const [cid, uid, seq] = params;
        const conv = conversations.get(cid);
        const part = participants.get(`${cid}:${uid}`);
        if (!conv || !part || seq > conv.last_message_seq) return { rowCount: 0, rows: [] };
        part.last_read_seq = Math.max(part.last_read_seq, Number(seq));
        return { rowCount: 1, rows: [{ last_read_seq: part.last_read_seq }] };
      }

      return { rowCount: 0, rows: [] };
    };
  }

  const mockDatabase = {
    query: (sql, params) => createQueryHandler()(sql, params),
    connect: async () => {
      const txState = { releaseLock: null };
      return {
        query: createQueryHandler(txState),
        release() {
          if (txState.releaseLock) {
            const rel = txState.releaseLock;
            txState.releaseLock = null;
            rel();
          }
        },
      };
    },
  };

  const depPath = require.resolve('../src/config/dependencies');
  const prevDep = require.cache[depPath];
  require.cache[depPath] = {
    id: depPath,
    filename: depPath,
    loaded: true,
    exports: { database: mockDatabase, readiness: async () => ({ status: 'UP' }) },
  };
  for (const mod of [
    '../src/config/environment',
    '../src/middleware/auth',
    '../src/domain/productivity',
    '../src/domain/sendMessage',
    '../src/routes/productivityRoutes',
    '../src/routes/moderationAndAttachmentRoutes',
    '../src/routes/conversationRoutes',
    '../src/app',
  ]) {
    delete require.cache[require.resolve(mod)];
  }

  const appServer = http.createServer(require('../src/app'));
  await new Promise(resolve => appServer.listen(0, '127.0.0.1', resolve));
  t.after(() => {
    appServer.close();
    if (prevDep) require.cache[depPath] = prevDep;
  });

  const base = `http://127.0.0.1:${appServer.address().port}/api/v1/chat`;
  const signToken = (uid, role) =>
    new SignJWT({ userId: uid, role, typ: 'access' })
      .setProtectedHeader({ alg: 'RS256', kid: 'chat-qr-key' })
      .setIssuer('chat-qr-issuer')
      .setExpirationTime('10m')
      .sign(privateKey);

  const vendorToken = await signToken(vendorId, 'VENDOR');
  const organizerToken = await signToken(organizerId, 'ORGANIZER');
  const attendeeToken = await signToken(attendeeId, 'ATTENDEE');

  async function api(route, token, method = 'GET', payload) {
    const response = await fetch(`${base}${route}`, {
      method,
      headers: {
        Authorization: `Bearer ${token}`,
        ...(payload ? { 'Content-Type': 'application/json' } : {}),
      },
      ...(payload ? { body: JSON.stringify(payload) } : {}),
    });
    return { status: response.status, body: await response.json() };
  }

  // 1. ATTENDEE is forbidden from Quick Replies and Auto-away
  assert.equal((await api('/quick-replies', attendeeToken)).status, 403);
  assert.equal((await api('/auto-away', attendeeToken)).status, 403);

  // 2. Quick Replies lifecycle: empty initially -> seed defaults -> CRUD -> delete all stays empty
  let qrList = await api('/quick-replies', vendorToken);
  assert.equal(qrList.status, 200);
  assert.equal(qrList.body.quickReplies.length, 0);
  assert.equal(qrList.body.suggestedDefaults.length, 3);

  const seeded = await api('/quick-replies/seed-defaults', vendorToken, 'POST');
  assert.equal(seeded.status, 201);
  assert.equal(seeded.body.quickReplies.length, 3);

  const customQr = await api('/quick-replies', vendorToken, 'POST', {
    shortcut: '/amthanh',
    title: 'Gói âm thanh tiêu chuẩn',
    body: 'Gói âm thanh hội trường 500 khách bao gồm 2 loa array và bàn mixer kỹ thuật số.',
  });
  assert.equal(customQr.status, 201);
  assert.equal(customQr.body.quickReply.shortcut, 'amthanh');

  // Duplicate shortcut returns 409 SHORTCUT_ALREADY_EXISTS
  const dupQr = await api('/quick-replies', vendorToken, 'POST', {
    shortcut: 'amthanh',
    title: 'Trùng phím tắt',
    body: 'Nội dung khác',
  });
  assert.equal(dupQr.status, 409);
  assert.equal(dupQr.body.code, 'SHORTCUT_ALREADY_EXISTS');

  // Update quick reply
  const updatedQr = await api(`/quick-replies/${customQr.body.quickReply.id}`, vendorToken, 'PUT', {
    shortcut: 'amthanh_pro',
    title: 'Gói âm thanh Pro',
    body: 'Đã cập nhật nội dung gói âm thanh Pro.',
  });
  assert.equal(updatedQr.status, 200);
  assert.equal(updatedQr.body.quickReply.shortcut, 'amthanh_pro');

  // Delete all quick replies -> GET /quick-replies remains empty (never auto-recreates deleted items)
  qrList = await api('/quick-replies', vendorToken);
  for (const item of qrList.body.quickReplies) {
    const del = await api(`/quick-replies/${item.id}`, vendorToken, 'DELETE');
    assert.equal(del.status, 200);
  }
  qrList = await api('/quick-replies', vendorToken);
  assert.equal(qrList.body.quickReplies.length, 0);

  // 3. Auto-away PII filter & strict boolean type check at save time
  const stringBooleanAttempt = await api('/auto-away', vendorToken, 'PUT', {
    enabled: 'false',
    scheduleEnabled: 'false',
    messageBody: 'Hiện đội ngũ đang bận thi công.',
  });
  assert.equal(stringBooleanAttempt.status, 400);
  assert.equal(stringBooleanAttempt.body.code, 'INVALID_REQUEST');

  const piiAttempt = await api('/auto-away', vendorToken, 'PUT', {
    enabled: true,
    scheduleEnabled: false,
    messageBody: 'Đang bận thi công, vui lòng gọi 0912345678.',
  });
  assert.equal(piiAttempt.status, 400);
  assert.equal(piiAttempt.body.code, 'CONTACT_INFO_NOT_ALLOWED');

  const saveVendorAway = await api('/auto-away', vendorToken, 'PUT', {
    enabled: true,
    scheduleEnabled: false,
    startTime: '22:00',
    endTime: '07:30',
    timezone: 'Asia/Ho_Chi_Minh',
    messageBody:
      'Cảm ơn bạn đã quan tâm đến dịch vụ! Hiện đội ngũ đang thi công ngoài hiện trường và sẽ phản hồi báo giá chi tiết sớm nhất.',
  });
  assert.equal(saveVendorAway.status, 200);
  assert.equal(saveVendorAway.body.settings.enabled, true);
  assert.equal(saveVendorAway.body.settings.isCurrentlyActive, true);

  // Client cannot spoof kind = 'AUTO_AWAY'
  const spoofAttempt = await api(`/conversations/${serviceConvId}/messages`, organizerToken, 'POST', {
    clientMessageId: 'spoof-1',
    kind: 'AUTO_AWAY',
    body: 'Fake auto away',
  });
  assert.equal(spoofAttempt.status, 400);

  // 4. Concurrent inquiries from Organizer -> only ONE Auto-away is generated, SLA remains PENDING
  const [concurrent1, concurrent2] = await Promise.all([
    api(`/conversations/${serviceConvId}/messages`, organizerToken, 'POST', {
      clientMessageId: 'org-msg-1',
      kind: 'TEXT',
      body: 'Chào Vendor, mình cần báo giá sự kiện ngày 20/12.',
    }),
    api(`/conversations/${serviceConvId}/messages`, organizerToken, 'POST', {
      clientMessageId: 'org-msg-2',
      kind: 'TEXT',
      body: 'Quy mô khoảng 300 khách tại Quận 1 nhé.',
    }),
  ]);
  assert.equal(concurrent1.status, 201);
  assert.equal(concurrent2.status, 201);

  const autoAwayMessagesInService = messages.filter(
    m => m.conversation_id === serviceConvId && m.kind === 'AUTO_AWAY'
  );
  assert.equal(autoAwayMessagesInService.length, 1, 'Must emit exactly 1 AUTO_AWAY across concurrent sends');

  // Verify idempotent retry returns the same message + autoAwayMessage without duplicating
  const firstTriggeredClientId = concurrent1.body.autoAwayMessage ? 'org-msg-1' : 'org-msg-2';
  const retryRes = await api(`/conversations/${serviceConvId}/messages`, organizerToken, 'POST', {
    clientMessageId: firstTriggeredClientId,
    kind: 'TEXT',
    body: 'Chào Vendor, mình cần báo giá sự kiện ngày 20/12.',
  });
  assert.equal(retryRes.status, 200);
  assert.ok(retryRes.body.autoAwayMessage);
  assert.equal(retryRes.body.autoAwayMessage.kind, 'AUTO_AWAY');

  // Verify SLA tracker is STILL PENDING (Auto-away did NOT stop SLA timer!)
  assert.equal(slaTrackers.get(serviceConvId)?.status, 'PENDING');
  assert.equal(slaTrackers.get(serviceConvId)?.first_response_at, null);

  // Verify two-way unread counts:
  // Vendor has 2 unread customer messages (seq 1 & 3, while seq 2 is Vendor's own AUTO_AWAY)
  const vendorUnread = await api('/unread-count', vendorToken);
  assert.equal(vendorUnread.body.unreadCount, 2);
  // Organizer has 1 unread message (Vendor's AUTO_AWAY)
  const organizerUnreadBeforeRead = await api('/unread-count', organizerToken);
  assert.equal(organizerUnreadBeforeRead.body.unreadCount, 1);

  // 5. Cooldown AND policy:
  // Even if last AUTO_AWAY was > 13 hours ago, without a real reply from Vendor (Condition A false), no new AUTO_AWAY fires
  autoAwayMessagesInService[0].created_at = new Date(Date.now() - 13 * 60 * 60 * 1000).toISOString();
  const orgMsg3 = await api(`/conversations/${serviceConvId}/messages`, organizerToken, 'POST', {
    clientMessageId: 'org-msg-3',
    kind: 'TEXT',
    body: 'Vendor ơi đã xem được yêu cầu chưa ạ?',
  });
  assert.equal(orgMsg3.status, 201);
  assert.equal(orgMsg3.body.autoAwayMessage, undefined, 'Must not re-emit AUTO_AWAY before Vendor sends a real reply');

  // Now Vendor sends a real reply (using a Quick Reply body) -> SLA completes (WITHIN_SLA)!
  const vendorRealReply = await api(`/conversations/${serviceConvId}/messages`, vendorToken, 'POST', {
    clientMessageId: 'vendor-real-1',
    kind: 'TEXT',
    body: 'Chào bạn! Bên mình đã nhận thông tin và gửi báo giá sơ bộ cho 300 khách nhé.',
  });
  assert.equal(vendorRealReply.status, 201);
  assert.equal(slaTrackers.get(serviceConvId)?.status, 'WITHIN_SLA');
  assert.ok(slaTrackers.get(serviceConvId)?.first_response_at);

  // If last AUTO_AWAY was only 2 hours ago (< 12h), even though Vendor sent a real reply, Condition B blocks new AUTO_AWAY
  autoAwayMessagesInService[0].created_at = new Date(Date.now() - 2 * 60 * 60 * 1000).toISOString();
  const orgMsg4Within12h = await api(`/conversations/${serviceConvId}/messages`, organizerToken, 'POST', {
    clientMessageId: 'org-msg-4',
    kind: 'TEXT',
    body: 'Cho mình hỏi thêm chi phí màn LED nhé.',
  });
  assert.equal(orgMsg4Within12h.status, 201);
  assert.equal(
    orgMsg4Within12h.body.autoAwayMessage,
    undefined,
    'Must not re-emit AUTO_AWAY when < 12h since previous AUTO_AWAY'
  );

  // Once BOTH Vendor has replied since last AUTO_AWAY AND >= 12h has elapsed, next inquiry triggers AUTO_AWAY
  autoAwayMessagesInService[0].created_at = new Date(Date.now() - 13 * 60 * 60 * 1000).toISOString();
  const orgMsg5After12h = await api(`/conversations/${serviceConvId}/messages`, organizerToken, 'POST', {
    clientMessageId: 'org-msg-5',
    kind: 'TEXT',
    body: 'Mình gửi thêm kích thước sân khấu nhé.',
  });
  assert.equal(orgMsg5After12h.status, 201);
  assert.ok(orgMsg5After12h.body.autoAwayMessage, 'Should emit new AUTO_AWAY when both Condition A and Condition B hold');
  assert.equal(orgMsg5After12h.body.autoAwayMessage.kind, 'AUTO_AWAY');

  // 6. EVENT conversation: Organizer Auto-away does NOT reset PRE_SALE 3-message limit or set handling_status = ANSWERED
  await api('/auto-away', organizerToken, 'PUT', {
    enabled: true,
    scheduleEnabled: false,
    messageBody: 'Ban Tổ Chức hiện đang ngoài giờ trực hỗ trợ, chúng tôi sẽ phản hồi sớm nhất.',
  });

  const att1 = await api(`/conversations/${eventConvId}/messages`, attendeeToken, 'POST', {
    clientMessageId: 'att-1',
    kind: 'TEXT',
    body: 'Cho mình hỏi sự kiện có bãi gửi ô tô không ạ?',
  });
  assert.equal(att1.status, 201);
  assert.ok(att1.body.autoAwayMessage);
  assert.equal(att1.body.autoAwayMessage.sender_role, 'ORGANIZER');
  assert.equal(att1.body.autoAwayMessage.kind, 'AUTO_AWAY');
  assert.equal(conversations.get(eventConvId).handling_status, 'OPEN');

  const att2 = await api(`/conversations/${eventConvId}/messages`, attendeeToken, 'POST', {
    clientMessageId: 'att-2',
    kind: 'TEXT',
    body: 'Trẻ em dưới 1m2 có cần mua vé không?',
  });
  assert.equal(att2.status, 201);

  const att3 = await api(`/conversations/${eventConvId}/messages`, attendeeToken, 'POST', {
    clientMessageId: 'att-3',
    kind: 'TEXT',
    body: 'Cổng check-in mở lúc mấy giờ ạ?',
  });
  assert.equal(att3.status, 201);

  // 4th unanswered PRE_SALE message MUST be blocked with 429 even though Organizer's AUTO_AWAY was emitted at seq=2
  const att4Blocked = await api(`/conversations/${eventConvId}/messages`, attendeeToken, 'POST', {
    clientMessageId: 'att-4',
    kind: 'TEXT',
    body: 'Tin nhắn thứ 4 vượt quá giới hạn PRE_SALE',
  });
  assert.equal(att4Blocked.status, 429);
  assert.equal(att4Blocked.body.code, 'PRE_SALE_MESSAGE_LIMIT');

  // Organizer sends a real reply -> handling_status transitions to ANSWERED and resets PRE_SALE limit
  const orgEventReply = await api(`/conversations/${eventConvId}/messages`, organizerToken, 'POST', {
    clientMessageId: 'org-evt-reply-1',
    kind: 'TEXT',
    body: 'Chào bạn! Sự kiện có bãi đỗ ô tô tại cổng chính và trẻ dưới 1m2 được miễn phí nhé.',
  });
  assert.equal(orgEventReply.status, 201);
  assert.equal(conversations.get(eventConvId).handling_status, 'ANSWERED');

  const att4AllowedAfterRealReply = await api(`/conversations/${eventConvId}/messages`, attendeeToken, 'POST', {
    clientMessageId: 'att-4-after-reply',
    kind: 'TEXT',
    body: 'Cảm ơn Ban Tổ Chức nhiều ạ!',
  });
  assert.equal(att4AllowedAfterRealReply.status, 201);
});

test('Migration 0006 schema contract matches all columns referenced in productivity domain and routes', () => {
  const fs = require('node:fs');
  const path = require('node:path');
  const migration0006 = require('../migrations/1700000000006_quick_replies_and_auto_away');

  const upStatements = [];
  const downStatements = [];
  migration0006.up({ sql: sql => upStatements.push(sql) });
  migration0006.down({ sql: sql => downStatements.push(sql) });

  const ddl = upStatements.join('\n');
  assert.match(ddl, /CREATE TABLE chat_quick_replies/i);
  assert.match(ddl, /CREATE TABLE chat_auto_away_settings/i);
  assert.match(downStatements.join('\n'), /DROP TABLE IF EXISTS chat_auto_away_settings, chat_quick_replies/i);

  function extractTableColumns(sqlText, tableName) {
    const regex = new RegExp(`CREATE\\s+TABLE\\s+${tableName}\\s*\\(([\\s\\S]*?)\\);`, 'i');
    const match = sqlText.match(regex);
    assert.ok(match, `Table ${tableName} must be defined in migration 0006`);
    const columns = new Set();
    for (const rawLine of match[1].split('\n')) {
      const line = rawLine.trim().replace(/,$/, '');
      if (!line || /^(UNIQUE|PRIMARY|CHECK|FOREIGN|CONSTRAINT)\b/i.test(line)) continue;
      const colMatch = line.match(/^([a-z_][a-z0-9_]*)\s+/i);
      if (colMatch) columns.add(colMatch[1].toLowerCase());
    }
    return columns;
  }

  const qrColumns = extractTableColumns(ddl, 'chat_quick_replies');
  for (const requiredCol of [
    'id',
    'user_id',
    'role',
    'shortcut',
    'title',
    'body',
    'sort_order',
    'created_at',
    'updated_at',
  ]) {
    assert.equal(qrColumns.has(requiredCol), true, `chat_quick_replies missing column ${requiredCol}`);
  }

  const awayColumns = extractTableColumns(ddl, 'chat_auto_away_settings');
  for (const requiredCol of [
    'user_id',
    'role',
    'enabled',
    'schedule_enabled',
    'start_time',
    'end_time',
    'timezone',
    'message_body',
    'updated_at',
  ]) {
    assert.equal(awayColumns.has(requiredCol), true, `chat_auto_away_settings missing column ${requiredCol}`);
  }

  // Verify every `s.<col>` reference in productivity.js exists on chat_auto_away_settings
  const domainSource = fs.readFileSync(
    path.resolve(__dirname, '../src/domain/productivity.js'),
    'utf8'
  );
  for (const match of domainSource.matchAll(/\bs\.([a-z_][a-z0-9_]*)\b/g)) {
    const col = match[1];
    assert.equal(
      awayColumns.has(col),
      true,
      `productivity.js references s.${col} which is not in chat_auto_away_settings migration`
    );
  }

  // Verify every `r.<col>` reference in moderationAndAttachmentRoutes.js exists on message_reports migration 0001
  const migration0001 = require('../migrations/1700000000001_add_message_moderation_and_audit');
  const m1Statements = [];
  migration0001.up({ sql: sql => m1Statements.push(sql) });
  const m1Ddl = m1Statements.join('\n');
  const reportColsMatch = m1Ddl.match(/CREATE\s+TABLE\s+message_reports\s*\(([\s\S]*?)\);/i);
  assert.ok(reportColsMatch, 'message_reports must be defined in migration 0001');
  const reportColumns = new Set(
    reportColsMatch[1]
      .split(',')
      .map(part => part.trim().match(/^([a-z_][a-z0-9_]*)\s+/i)?.[1]?.toLowerCase())
      .filter(Boolean)
  );
  const modSource = fs.readFileSync(
    path.resolve(__dirname, '../src/routes/moderationAndAttachmentRoutes.js'),
    'utf8'
  );
  for (const match of modSource.matchAll(/\br\.([a-z_][a-z0-9_]*)\b/g)) {
    const col = match[1];
    assert.equal(
      reportColumns.has(col),
      true,
      `moderationAndAttachmentRoutes.js references r.${col} which is not in message_reports migration`
    );
  }
});

test('PostgreSQL migration 0006 & real SQL execution for Quick Replies and Auto-away', async () => {
  const path = require('node:path');
  const { Client } = require('pg');
  const { runner } = require('node-pg-migrate');

  const dbConfig = {
    host: process.env.CHAT_DB_HOST || '127.0.0.1',
    port: Number(process.env.CHAT_DB_PORT || 55432),
    database: process.env.CHAT_DB_NAME || 'chat_db',
    user: process.env.CHAT_DB_USER || 'chat_owner',
    password: process.env.CHAT_DB_PASSWORD || 'local-chat-only',
    connectionTimeoutMillis: 3000,
  };

  const admin = new Client(dbConfig);
  await admin.connect();

  const schema = `chat_qr_pg_${randomUUID().replace(/-/g, '')}`;
  let appServer;
  let dependencyServer;
  let dependencies;
  try {
    await admin.query(`CREATE SCHEMA "${schema}"`);
    await runner({
      databaseUrl: dbConfig,
      dir: path.resolve(__dirname, '../migrations'),
      direction: 'up',
      migrationsTable: 'pgmigrations',
      schema,
      migrationsSchema: schema,
      count: Infinity,
      logger: { info() {}, warn() {}, error() {} },
    });

    const { privateKey, publicKey } = await generateKeyPair('RS256');
    const publicJwk = { ...(await exportJWK(publicKey)), kid: 'pg-qr-key', alg: 'RS256', use: 'sig' };

    dependencyServer = http.createServer((req, res) => {
      const url = new URL(req.url, 'http://127.0.0.1');
      res.setHeader('Content-Type', 'application/json');
      if (url.pathname === '/jwks') return res.end(JSON.stringify({ keys: [publicJwk] }));
      if (url.pathname === '/api/v1/internal/marketplace/context-verify') {
        return res.end(
          JSON.stringify({
            organizerId: 'org-pg-1',
            vendorId: 'vendor-pg-1',
            title: 'Gói Âm Thanh PG',
            organizerName: 'Organizer PG',
            vendorName: 'Vendor PG',
            contactUnlocked: false,
          })
        );
      }
      res.statusCode = 404;
      res.end('{}');
    });
    await new Promise(resolve => dependencyServer.listen(0, '127.0.0.1', resolve));
    const depUrl = `http://127.0.0.1:${dependencyServer.address().port}`;

    process.env.AUTH_JWKS_URI = `${depUrl}/jwks`;
    process.env.AUTH_ISSUER = 'pg-qr-issuer';
    process.env.MARKETPLACE_INTERNAL_URL = depUrl;
    process.env.CHAT_MARKETPLACE_INTERNAL_TOKEN = 'pg-secret';
    process.env.CHAT_DB_HOST = dbConfig.host;
    process.env.CHAT_DB_PORT = String(dbConfig.port);
    process.env.CHAT_DB_PASSWORD = dbConfig.password;
    process.env.PGOPTIONS = `-c search_path=${schema}`;

    for (const mod of [
      '../src/config/environment',
      '../src/config/dependencies',
      '../src/middleware/auth',
      '../src/integration/marketplaceClient',
      '../src/domain/productivity',
      '../src/domain/sendMessage',
      '../src/routes/productivityRoutes',
      '../src/routes/moderationAndAttachmentRoutes',
      '../src/routes/conversationRoutes',
      '../src/app',
    ]) {
      delete require.cache[require.resolve(mod)];
    }

    dependencies = require('../src/config/dependencies');
    appServer = http.createServer(require('../src/app'));
    await new Promise(resolve => appServer.listen(0, '127.0.0.1', resolve));

    const base = `http://127.0.0.1:${appServer.address().port}/api/v1/chat`;
    const signToken = (uid, role) =>
      new SignJWT({ userId: uid, role, typ: 'access' })
        .setProtectedHeader({ alg: 'RS256', kid: 'pg-qr-key' })
        .setIssuer('pg-qr-issuer')
        .setExpirationTime('5m')
        .sign(privateKey);

    const orgToken = await signToken('org-pg-1', 'ORGANIZER');
    const vendorToken = await signToken('vendor-pg-1', 'VENDOR');

    async function api(route, token, method = 'GET', payload) {
      const response = await fetch(`${base}${route}`, {
        method,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(payload ? { 'Content-Type': 'application/json' } : {}),
        },
        ...(payload ? { body: JSON.stringify(payload) } : {}),
      });
      return { status: response.status, body: await response.json() };
    }

    // 1. Seed default quick replies on real PostgreSQL
    const seedRes = await api('/quick-replies/seed-defaults', vendorToken, 'POST');
    assert.equal(seedRes.status, 201);
    assert.equal(seedRes.body.quickReplies.length, 3);
    assert.equal(seedRes.body.quickReplies[0].role, 'VENDOR');
    assert.equal(seedRes.body.quickReplies[0].sort_order, 0);

    // 2. Create conversation + initialMessage BEFORE vendor configures auto-away (table chat_auto_away_settings is empty)
    const convBeforeAway = await api('/conversations', orgToken, 'POST', {
      contextType: 'SERVICE',
      contextId: 'srv-pg-before-away',
      initialMessage: {
        clientMessageId: 'pg-msg-before-away',
        kind: 'TEXT',
        body: 'Tin nhắn khi bảng auto-away đang trống.',
      },
    });
    assert.equal(convBeforeAway.status, 201);
    assert.equal(convBeforeAway.body.autoAwayMessage, undefined);

    // 3. Configure Auto-away on real PostgreSQL
    const putAway = await api('/auto-away', vendorToken, 'PUT', {
      enabled: true,
      scheduleEnabled: false,
      startTime: '22:00',
      endTime: '07:30',
      timezone: 'Asia/Ho_Chi_Minh',
      messageBody: 'Hiện đội ngũ đang thi công sự kiện, chúng tôi sẽ phản hồi báo giá chi tiết sớm nhất.',
    });
    assert.equal(putAway.status, 200);
    assert.equal(putAway.body.settings.role, 'VENDOR');
    assert.equal(putAway.body.settings.enabled, true);

    // 4. Send message on real PostgreSQL -> triggers AUTO_AWAY in same transaction while keeping SLA PENDING
    const convWithAway = await api('/conversations', orgToken, 'POST', {
      contextType: 'SERVICE',
      contextId: 'srv-pg-with-away',
      initialMessage: {
        clientMessageId: 'pg-msg-with-away',
        kind: 'TEXT',
        body: 'Chào Vendor, báo giá giúp mình gói âm thanh nhé!',
      },
    });
    assert.equal(convWithAway.status, 201);
    assert.ok(convWithAway.body.autoAwayMessage);
    assert.equal(convWithAway.body.autoAwayMessage.kind, 'AUTO_AWAY');
    assert.equal(convWithAway.body.autoAwayMessage.seq, '2');

    const slaRow = await admin.query(
      `SELECT status, first_response_at FROM "${schema}".vendor_sla_trackers WHERE conversation_id = $1`,
      [convWithAway.body.id]
    );
    assert.equal(slaRow.rowCount, 1);
    assert.equal(slaRow.rows[0].status, 'PENDING');
    assert.equal(slaRow.rows[0].first_response_at, null);

    // 5. Verify report, admin list reports, and admin redact message on real PostgreSQL
    const adminToken = await signToken('admin-pg-1', 'ADMIN');
    const reportRes = await api(
      `/conversations/${convWithAway.body.id}/messages/${convWithAway.body.message.id}/report`,
      vendorToken,
      'POST',
      { reason: 'Kiểm tra báo cáo tin nhắn trên PostgreSQL thật' }
    );
    assert.equal(reportRes.status, 201);

    const listReportsRes = await api('/admin/reports?status=OPEN', adminToken);
    assert.equal(listReportsRes.status, 200);
    assert.equal(listReportsRes.body.reports.length, 1);

    const redactRes = await api(
      `/admin/messages/${convWithAway.body.message.id}/redact`,
      adminToken,
      'POST',
      { reason: 'Ẩn tin nhắn vi phạm khi nghiệm thu PostgreSQL' }
    );
    assert.equal(redactRes.status, 200);

    const resolvedReportsRes = await api('/admin/reports?status=RESOLVED', adminToken);
    assert.equal(resolvedReportsRes.status, 200);
    assert.equal(resolvedReportsRes.body.reports.length, 1);
    assert.equal(resolvedReportsRes.body.reports[0].resolved_by, 'admin-pg-1');
    assert.equal(resolvedReportsRes.body.reports[0].reviewed_by, 'admin-pg-1');
  } finally {
    if (appServer) await new Promise(resolve => appServer.close(resolve));
    if (dependencyServer) await new Promise(resolve => dependencyServer.close(resolve));
    if (dependencies) await dependencies.closeDependencies();
    await admin.query(`DROP SCHEMA IF EXISTS "${schema}" CASCADE`).catch(() => {});
    await admin.end().catch(() => {});
  }
});

