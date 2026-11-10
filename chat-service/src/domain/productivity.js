const { randomUUID } = require('node:crypto');
const { filterContact } = require('./contactFilter');

const DEFAULT_TIMEZONE = 'Asia/Ho_Chi_Minh';
const AUTO_AWAY_COOLDOWN_MS = 12 * 60 * 60 * 1000;

const DEFAULT_QUICK_REPLIES_BY_ROLE = {
  VENDOR: [
    {
      shortcut: 'baogia',
      title: 'Báo giá & Khảo sát nhu cầu',
      body: 'Chào bạn! Cảm ơn bạn đã quan tâm đến dịch vụ của chúng tôi. Để gửi báo giá chi tiết và sát nhu cầu nhất, bạn vui lòng cho biết ngày dự kiến tổ chức, địa điểm và quy mô khách mời nhé!',
      sortOrder: 0,
    },
    {
      shortcut: 'lichhen',
      title: 'Xác nhận lịch trống & Khảo sát',
      body: 'Hiện tại bên mình vẫn còn lịch trống vào ngày bạn dự kiến. Bạn có muốn trao đổi chi tiết các hạng mục hoặc hẹn lịch khảo sát trực tiếp qua hệ thống không ạ?',
      sortOrder: 1,
    },
    {
      shortcut: 'hopdong',
      title: 'Quy trình đặt cọc & Hợp đồng trên sàn',
      body: 'Sau khi thống nhất các hạng mục dịch vụ, hai bên sẽ xác nhận Booking và đặt cọc trực tiếp trên Prestige Planner để được bảo vệ quyền lợi giao dịch và mở khóa thông tin phối hợp chi tiết nhé!',
      sortOrder: 2,
    },
  ],
  ORGANIZER: [
    {
      shortcut: 'guixe',
      title: 'Thông tin bãi đỗ xe sự kiện',
      body: 'Chào bạn! Khu vực tổ chức sự kiện có bãi đỗ xe máy và ô tô ngay tại cổng chính. Bạn vui lòng đến sớm 20–30 phút trước giờ check-in để thuận tiện gửi xe và di chuyển vào sảnh nhé!',
      sortOrder: 0,
    },
    {
      shortcut: 'treem',
      title: 'Quy định vé trẻ em',
      body: 'Chào bạn! Về quy định vé trẻ em: trẻ em dưới 1m2 đi cùng người lớn được miễn phí vào cổng; trẻ từ 1m2 trở lên áp dụng mức vé tiêu chuẩn của sự kiện ạ.',
      sortOrder: 1,
    },
    {
      shortcut: 'hoanve',
      title: 'Chính sách đổi trả & Hỗ trợ vé',
      body: 'Chào bạn! Vé sự kiện áp dụng chính sách hoàn/đổi theo quy định công bố trên trang sự kiện. Nếu cần kiểm tra tình trạng vé, bạn vui lòng để lại thông tin tại đây để Ban Tổ Chức hỗ trợ nhé!',
      sortOrder: 2,
    },
  ],
};

const DEFAULT_AUTO_AWAY_MESSAGE_BY_ROLE = {
  VENDOR:
    'Cảm ơn bạn đã quan tâm đến dịch vụ của chúng tôi! Hiện đội ngũ đang ngoài giờ làm việc / đang thi công tại sự kiện. Chúng tôi đã nhận được yêu cầu và sẽ phản hồi báo giá chi tiết cho bạn sớm nhất. Bạn vui lòng để lại quy mô khách và ngày dự kiến tổ chức nhé!',
  ORGANIZER:
    'Cảm ơn bạn đã nhắn tin cho Ban Tổ Chức! Hiện chúng tôi đang ngoài khung giờ trực hỗ trợ trực tuyến. Tin nhắn của bạn đã được ghi nhận và Ban Tổ Chức sẽ phản hồi sớm nhất khi quay lại làm việc.',
};

const publicMessageColumns = `id, conversation_id, seq, sender_id, sender_role, client_message_id,
  kind, body, payload, moderation_status, created_at`;

function normalizeProductiveRole(rawRole) {
  const upper = String(rawRole || '').trim().toUpperCase().replace(/^ROLE_/, '');
  if (upper === 'VENDOR' || upper === 'ORGANIZER') return upper;
  return null;
}

function requireProductiveRole(req, fail) {
  const role = normalizeProductiveRole(req.auth?.role);
  if (!role) {
    throw fail(403, 'FORBIDDEN', 'Only VENDOR and ORGANIZER accounts can manage quick replies and auto-away');
  }
  return role;
}

function normalizeShortcut(rawShortcut) {
  if (typeof rawShortcut !== 'string') return '';
  return rawShortcut.trim().replace(/^\/+/, '').toLowerCase();
}

function validateQuickReplyInput(input, fail) {
  if (!input || typeof input !== 'object' || Array.isArray(input)) {
    throw fail(400, 'INVALID_REQUEST', 'Invalid quick reply payload');
  }
  const shortcut = normalizeShortcut(input.shortcut);
  if (!/^[a-z0-9][a-z0-9_-]{1,31}$/.test(shortcut)) {
    throw fail(
      400,
      'INVALID_SHORTCUT',
      'Shortcut must be 2-32 characters and contain only lowercase letters, digits, hyphens, or underscores'
    );
  }
  const title = typeof input.title === 'string' ? input.title.trim() : '';
  if (!title || title.length > 120) {
    throw fail(400, 'INVALID_REQUEST', 'Title must be between 1 and 120 characters');
  }
  const body = typeof input.body === 'string' ? input.body.trim() : '';
  if (!body || body.length > 2000) {
    throw fail(400, 'INVALID_REQUEST', 'Body must be between 1 and 2000 characters');
  }
  let sortOrder = 0;
  if (input.sortOrder !== undefined) {
    const parsedOrder = Number(input.sortOrder);
    if (!Number.isSafeInteger(parsedOrder) || parsedOrder < 0 || parsedOrder > 1000) {
      throw fail(400, 'INVALID_REQUEST', 'Invalid sortOrder');
    }
    sortOrder = parsedOrder;
  }
  return { shortcut, title, body, sortOrder };
}

function isValidTimezone(timezone) {
  if (typeof timezone !== 'string' || !timezone.trim() || timezone.length > 64) {
    return false;
  }
  try {
    new Intl.DateTimeFormat('en-US', { timeZone: timezone.trim() });
    return true;
  } catch (_) {
    return false;
  }
}

function parseTimeHHMM(value) {
  if (typeof value !== 'string') return null;
  const match = value.trim().match(/^([01]\d|2[0-3]):([0-5]\d)$/);
  if (!match) return null;
  const hours = Number(match[1]);
  const minutes = Number(match[2]);
  return {
    formatted: `${match[1]}:${match[2]}`,
    totalMinutes: hours * 60 + minutes,
  };
}

function validateAutoAwayInput(input, role, fail) {
  if (!input || typeof input !== 'object' || Array.isArray(input)) {
    throw fail(400, 'INVALID_REQUEST', 'Invalid auto-away payload');
  }
  if (typeof input.enabled !== 'boolean') {
    throw fail(400, 'INVALID_REQUEST', 'enabled must be a boolean');
  }
  if (input.scheduleEnabled !== undefined && typeof input.scheduleEnabled !== 'boolean') {
    throw fail(400, 'INVALID_REQUEST', 'scheduleEnabled must be a boolean');
  }
  const enabled = input.enabled;
  const scheduleEnabled = input.scheduleEnabled ?? false;
  const startRaw = input.startTime !== undefined ? input.startTime : '22:00';
  const endRaw = input.endTime !== undefined ? input.endTime : '07:30';
  const parsedStart = parseTimeHHMM(startRaw);
  const parsedEnd = parseTimeHHMM(endRaw);
  if (!parsedStart || !parsedEnd) {
    throw fail(400, 'INVALID_TIME_FORMAT', 'startTime and endTime must be in HH:MM (24-hour) format');
  }
  if (scheduleEnabled && parsedStart.totalMinutes === parsedEnd.totalMinutes) {
    throw fail(
      400,
      'INVALID_SCHEDULE_WINDOW',
      'startTime and endTime cannot be identical when scheduleEnabled is true'
    );
  }
  const timezone =
    input.timezone !== undefined && input.timezone !== null && String(input.timezone).trim()
      ? String(input.timezone).trim()
      : DEFAULT_TIMEZONE;
  if (!isValidTimezone(timezone)) {
    throw fail(400, 'INVALID_TIMEZONE', 'Invalid IANA timezone');
  }

  const defaultBody = DEFAULT_AUTO_AWAY_MESSAGE_BY_ROLE[role] || DEFAULT_AUTO_AWAY_MESSAGE_BY_ROLE.VENDOR;
  const messageBody =
    input.messageBody !== undefined && input.messageBody !== null
      ? String(input.messageBody).trim()
      : defaultBody;
  if (!messageBody || messageBody.length > 2000) {
    throw fail(400, 'INVALID_REQUEST', 'Auto-away messageBody must be between 1 and 2000 characters');
  }

  const contactCheck = filterContact(messageBody);
  if (contactCheck.masked) {
    throw fail(
      400,
      'CONTACT_INFO_NOT_ALLOWED',
      'Auto-away message cannot contain phone numbers, emails, external links, or off-platform contact information'
    );
  }

  return {
    enabled,
    scheduleEnabled,
    startTime: parsedStart.formatted,
    endTime: parsedEnd.formatted,
    timezone,
    messageBody,
  };
}

function getCurrentMinutesInTimezone(timezone, now = new Date()) {
  const safeTz = isValidTimezone(timezone) ? timezone : DEFAULT_TIMEZONE;
  const formatter = new Intl.DateTimeFormat('en-GB', {
    timeZone: safeTz,
    hour: '2-digit',
    minute: '2-digit',
    hourCycle: 'h23',
  });
  const parts = formatter.formatToParts(now);
  const hourPart = parts.find(p => p.type === 'hour')?.value ?? '00';
  const minutePart = parts.find(p => p.type === 'minute')?.value ?? '00';
  return Number(hourPart) * 60 + Number(minutePart);
}

function isWithinScheduleWindow(startTime, endTime, timezone = DEFAULT_TIMEZONE, now = new Date()) {
  const start = parseTimeHHMM(startTime);
  const end = parseTimeHHMM(endTime);
  if (!start || !end) return false;
  if (start.totalMinutes === end.totalMinutes) return false;
  const currentMinutes = getCurrentMinutesInTimezone(timezone, now);
  if (start.totalMinutes < end.totalMinutes) {
    return currentMinutes >= start.totalMinutes && currentMinutes < end.totalMinutes;
  }
  // Overnight window (e.g. 22:00 -> 07:30)
  return currentMinutes >= start.totalMinutes || currentMinutes < end.totalMinutes;
}

function isAutoAwayActive(settings, now = new Date()) {
  if (!settings) return false;
  if (settings.enabled === true) return true;
  if (settings.schedule_enabled === true) {
    return isWithinScheduleWindow(settings.start_time, settings.end_time, settings.timezone, now);
  }
  return false;
}

function resolveAutoAwayRecipient(conversation) {
  if (!conversation) return null;
  if (
    ['SERVICE', 'BOOKING', 'RFP'].includes(conversation.context_type) &&
    conversation.participant_role === 'ORGANIZER' &&
    conversation.vendor_id
  ) {
    return { userId: conversation.vendor_id, role: 'VENDOR' };
  }
  if (
    conversation.context_type === 'EVENT' &&
    conversation.participant_role === 'ATTENDEE' &&
    conversation.organizer_id
  ) {
    return { userId: conversation.organizer_id, role: 'ORGANIZER' };
  }
  return null;
}

async function maybeInsertAutoAwayInTransaction(
  client,
  { conversation, triggerMessage, shouldMask = true, now = new Date() }
) {
  if (!triggerMessage || triggerMessage.kind === 'AUTO_AWAY') return null;
  const recipient = resolveAutoAwayRecipient(conversation);
  if (!recipient || !recipient.userId || recipient.userId === triggerMessage.sender_id) {
    return null;
  }

  const settingResult = await client.query(
    `SELECT s.user_id, s.role, s.enabled, s.schedule_enabled, s.start_time, s.end_time, s.timezone, s.message_body
     FROM chat_auto_away_settings s
     JOIN conversation_participants p
       ON p.conversation_id = $1 AND p.user_id = s.user_id AND p.left_at IS NULL
     WHERE s.user_id = $2`,
    [conversation.id, recipient.userId]
  );
  if (!settingResult.rowCount) return null;

  const settings = settingResult.rows[0];
  if (!isAutoAwayActive(settings, now)) return null;

  const historyResult = await client.query(
    `SELECT
       MAX(seq) FILTER (WHERE kind <> 'AUTO_AWAY') AS last_real_seq,
       MAX(seq) FILTER (WHERE kind = 'AUTO_AWAY') AS last_auto_seq,
       MAX(created_at) FILTER (WHERE kind = 'AUTO_AWAY') AS last_auto_at
     FROM messages
     WHERE conversation_id = $1 AND sender_id = $2`,
    [conversation.id, recipient.userId]
  );
  const history = historyResult.rows[0] || {};
  const lastRealSeq = history.last_real_seq !== null && history.last_real_seq !== undefined
    ? Number(history.last_real_seq)
    : null;
  const lastAutoSeq = history.last_auto_seq !== null && history.last_auto_seq !== undefined
    ? Number(history.last_auto_seq)
    : null;
  const lastAutoAt = history.last_auto_at ? new Date(history.last_auto_at) : null;

  // Condition A: No AUTO_AWAY has been sent since recipient's last real message
  const conditionA = lastAutoSeq === null || (lastRealSeq !== null && lastRealSeq > lastAutoSeq);
  if (!conditionA) return null;

  // Condition B: At least 12 hours have elapsed since the last AUTO_AWAY in this conversation
  const conditionB =
    lastAutoAt === null || now.getTime() - lastAutoAt.getTime() >= AUTO_AWAY_COOLDOWN_MS;
  if (!conditionB) return null;

  const rawBody = String(settings.message_body || '').trim();
  if (!rawBody) return null;

  // Defense-in-depth contact filter without counting toward AUTO_MODERATION
  const filtered = shouldMask ? filterContact(rawBody) : { body: rawBody, masked: false };
  const previewText = filtered.body;

  // Update conversation sequence and preview ONLY (preserve stage, handling_status, SLA, and last_read_seq)
  const seqResult = await client.query(
    `UPDATE conversations
     SET last_message_seq = last_message_seq + 1,
         last_message_at = NOW(),
         last_message_preview = LEFT($2, 255),
         updated_at = NOW()
     WHERE id = $1
     RETURNING last_message_seq`,
    [conversation.id, previewText]
  );

  const autoMessageId = randomUUID();
  const autoClientMessageId = `auto-away:${triggerMessage.id}`;
  const autoPayload = {
    autoAway: true,
    triggeredByMessageId: triggerMessage.id,
  };

  const inserted = await client.query(
    `INSERT INTO messages
      (id, conversation_id, seq, sender_id, sender_role, client_message_id, kind, body, payload, original_body, moderation_status)
     VALUES ($1, $2, $3, $4, $5, $6, 'AUTO_AWAY', $7, $8::jsonb, $9, $10)
     RETURNING ${publicMessageColumns}`,
    [
      autoMessageId,
      conversation.id,
      seqResult.rows[0].last_message_seq,
      recipient.userId,
      recipient.role,
      autoClientMessageId,
      filtered.body,
      JSON.stringify(autoPayload),
      filtered.masked ? rawBody : null,
      filtered.masked ? 'MASKED' : 'CLEAN',
    ]
  );

  const eventId = randomUUID();
  const envelope = {
    eventId,
    eventType: 'MessageReceived',
    eventVersion: 'v1',
    source: 'chat-service',
    payload: {
      conversationId: conversation.id,
      messageId: autoMessageId,
      seq: String(seqResult.rows[0].last_message_seq),
      senderId: recipient.userId,
      kind: 'AUTO_AWAY',
      body: filterContact(previewText).body,
      createdAt: inserted.rows[0].created_at,
    },
  };
  await client.query(
    `INSERT INTO outbox_events (id, aggregate_type, aggregate_id, event_type, payload)
     VALUES ($1, 'CONVERSATION', $2, 'MessageReceived', $3::jsonb)`,
    [eventId, conversation.id, JSON.stringify(envelope)]
  );

  return inserted.rows[0];
}

module.exports = {
  DEFAULT_TIMEZONE,
  AUTO_AWAY_COOLDOWN_MS,
  DEFAULT_QUICK_REPLIES_BY_ROLE,
  DEFAULT_AUTO_AWAY_MESSAGE_BY_ROLE,
  normalizeProductiveRole,
  requireProductiveRole,
  normalizeShortcut,
  validateQuickReplyInput,
  isValidTimezone,
  parseTimeHHMM,
  validateAutoAwayInput,
  isWithinScheduleWindow,
  isAutoAwayActive,
  resolveAutoAwayRecipient,
  maybeInsertAutoAwayInTransaction,
};

