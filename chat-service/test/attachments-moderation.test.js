const assert = require('node:assert/strict');
const http = require('node:http');
const { randomUUID } = require('node:crypto');
const test = require('node:test');
const { generateKeyPair, exportJWK, SignJWT } = require('jose');
const {
  MAX_ATTACHMENT_SIZE_BYTES,
  isAllowedMimeType,
  sanitizeFileName,
  toStagingObjectKey,
  createPresignedPutUrl,
  createPresignedGetUrl,
  setStorageAdapter,
  resetStorageAdapter,
} = require('../src/storage/s3Storage');

test('S3 SDK presigner generates PUT/GET URLs with separate staging and final keys', async () => {
  assert.equal(isAllowedMimeType('image/jpeg'), true);
  assert.equal(isAllowedMimeType('application/pdf'), true);
  assert.equal(isAllowedMimeType('application/x-msdownload'), false);
  assert.equal(sanitizeFileName('  báo giá: hợp đồng?.pdf '), 'báo giá_ hợp đồng_.pdf');
  assert.equal(toStagingObjectKey('chat/conv-1/att-1'), 'staging/chat/conv-1/att-1');

  const putPresigned = await createPresignedPutUrl({
    objectKey: 'chat/conv-1/att-1',
    mimeType: 'application/pdf',
    expiresInSeconds: 300,
  });
  const putUrl = new URL(putPresigned.uploadUrl);
  assert.match(putUrl.pathname, /\/prestige-chat-attachments\/staging\/chat\/conv-1\/att-1$/);
  assert.equal(putUrl.searchParams.get('X-Amz-Algorithm'), 'AWS4-HMAC-SHA256');
  assert.equal(putUrl.searchParams.get('X-Amz-Expires'), '300');
  assert.equal(putUrl.searchParams.get('X-Amz-SignedHeaders'), 'host');
  assert.equal(putUrl.searchParams.has('x-amz-checksum-crc32'), false);
  assert.match(putUrl.searchParams.get('X-Amz-Signature') || '', /^[0-9a-f]{64}$/);

  const getPresigned = await createPresignedGetUrl({
    objectKey: 'chat/conv-1/att-1',
    fileName: 'hop-dong.pdf',
    expiresInSeconds: 900,
  });
  const getUrl = new URL(getPresigned.downloadUrl);
  assert.match(getUrl.pathname, /\/prestige-chat-attachments\/chat\/conv-1\/att-1$/);
  assert.equal(getUrl.searchParams.get('X-Amz-Algorithm'), 'AWS4-HMAC-SHA256');
  assert.match(getUrl.searchParams.get('response-content-disposition') || '', /hop-dong\.pdf/);
});

test('REST endpoints: attachments presign/complete, user blocks, message reports & admin moderation', async t => {
  const { privateKey, publicKey } = await generateKeyPair('RS256');
  const publicJwk = { ...(await exportJWK(publicKey)), kid: 'chat-test-key', alg: 'RS256', use: 'sig' };
  const jwksServer = http.createServer((_req, res) => {
    res.setHeader('Content-Type', 'application/json');
    res.end(JSON.stringify({ keys: [publicJwk] }));
  });
  await new Promise(resolve => jwksServer.listen(0, '127.0.0.1', resolve));
  t.after(() => jwksServer.close());

  process.env.AUTH_JWKS_URI = `http://127.0.0.1:${jwksServer.address().port}/jwks`;
  process.env.AUTH_ISSUER = 'chat-test-issuer';

  const convId = randomUUID();
  const organizerId = 'organizer-u1';
  const vendorId = 'vendor-u1';
  const adminId = 'admin-u1';

  const attachments = new Map();
  const messages = new Map();
  const blocks = new Map();
  const reports = new Map();
  const auditLogs = [];
  const uploadedObjects = new Map();
  let lastSeq = 0;
  let loseCommitReply = false;
  let failDeleteKey = null;

  setStorageAdapter({
    async ensureBucketExists() {},
    createPresignedPutUrl({ objectKey }) {
      const stagingKey = toStagingObjectKey(objectKey);
      return { uploadUrl: `http://localhost:9000/prestige-chat-attachments/${stagingKey}?sig=put`, stagingObjectKey: stagingKey, expiresInSeconds: 300 };
    },
    createPresignedGetUrl({ objectKey }) {
      return { downloadUrl: `http://localhost:9000/prestige-chat-attachments/${objectKey}?sig=get`, expiresInSeconds: 900 };
    },
    async headObject(objectKey) {
      const obj = uploadedObjects.get(objectKey);
      if (!obj) return { exists: false };
      return { exists: true, contentLength: obj.sizeBytes, contentType: obj.mimeType, etag: obj.etag || '"etag-v1"' };
    },
    async promoteStagingObject(objectKey) {
      const stagingKey = toStagingObjectKey(objectKey);
      const src = uploadedObjects.get(stagingKey);
      if (!src) throw new Error('Staging object missing');
      if (uploadedObjects.has(objectKey)) return { finalObjectKey: objectKey };
      uploadedObjects.set(objectKey, { ...src });
      return { finalObjectKey: objectKey };
    },
    async deleteObject(objectKey) {
      if (objectKey === failDeleteKey) throw new Error('Storage temporarily unavailable');
      uploadedObjects.delete(objectKey);
    },
  });
  t.after(() => resetStorageAdapter());

  const queryHandler = async (sql, params = []) => {
    const normalized = sql.replace(/\s+/g, ' ').trim();
    if (normalized === 'COMMIT' && loseCommitReply) {
      loseCommitReply = false;
      throw new Error('Connection lost after commit');
    }
    if (normalized === 'BEGIN' || normalized === 'COMMIT' || normalized === 'ROLLBACK' || normalized.startsWith('SELECT pg_advisory_xact_lock')) {
      return { rowCount: 1, rows: [] };
    }
    if (normalized.includes('FROM conversations c JOIN conversation_participants p')) {
      const [cid, uid] = params;
      if (cid !== convId || ![organizerId, vendorId].includes(uid)) return { rowCount: 0, rows: [] };
      return {
        rowCount: 1,
        rows: [{
          id: convId,
          type: 'HUMAN_CHAT', // NOT NULL DEFAULT 'HUMAN_CHAT' in the real table
          context_type: 'SERVICE',
          context_id: 'srv-1',
          stage: 'INQUIRY',
          title: 'Dịch vụ Âm thanh Ánh sáng',
          vendor_id: vendorId,
          organizer_id: organizerId,
          participant_role: uid === organizerId ? 'ORGANIZER' : 'VENDOR',
          sla_tracking_eligible: false,
        }],
      };
    }
    if (normalized.includes('FROM user_blocks b JOIN conversation_participants p')) {
      const [, actor] = params;
      const partner = actor === organizerId ? vendorId : organizerId;
      const matched = [];
      if (blocks.has(`${actor}:${partner}`)) matched.push({ blocker_id: actor, blocked_id: partner });
      if (blocks.has(`${partner}:${actor}`)) matched.push({ blocker_id: partner, blocked_id: actor });
      return { rowCount: matched.length, rows: matched };
    }
    if (normalized.startsWith('SELECT 1 FROM conversation_participants WHERE conversation_id = $1 AND user_id = $2 AND left_at IS NULL')) {
      const [cid, uid] = params;
      const ok = cid === convId && [organizerId, vendorId].includes(uid);
      return { rowCount: ok ? 1 : 0, rows: ok ? [{ '?column?': 1 }] : [] };
    }
    if (normalized.includes('FROM message_reports r JOIN message_attachments a ON a.message_id = r.message_id')) {
      const [attId, cid] = params;
      const att = attachments.get(attId);
      if (!att || att.conversation_id !== cid || !att.message_id) return { rowCount: 0, rows: [] };
      for (const r of reports.values()) {
        if (r.message_id === att.message_id) return { rowCount: 1, rows: [{ id: r.id, message_id: r.message_id }] };
      }
      return { rowCount: 0, rows: [] };
    }
    if (normalized.includes('FROM message_reports r JOIN messages m ON m.id = r.message_id WHERE r.id = $1')) {
      const [rid] = params;
      const r = reports.get(rid);
      if (!r) return { rowCount: 0, rows: [] };
      const m = messages.get(r.message_id);
      return { rowCount: 1, rows: [{
        id: r.id,
        conversation_id: r.conversation_id,
        message_id: r.message_id,
        status: r.status,
        original_body: m.original_body,
        body: m.body,
        message_kind: m.kind,
        message_payload: m.payload,
        moderation_status: m.moderation_status,
      }] };
    }
    if (normalized.startsWith('INSERT INTO message_attachments')) {
      const [id, conversation_id, uploader_id, object_key, file_name, mime_type, size_bytes] = params;
      attachments.set(id, { id, conversation_id, uploader_id, object_key, file_name, mime_type, size_bytes, status: 'PENDING', message_id: null });
      return { rowCount: 1, rows: [] };
    }
    if (normalized.startsWith('SELECT * FROM message_attachments WHERE id = $1')) {
      const [id, cid, uid] = params;
      const att = attachments.get(id);
      if (!att || att.conversation_id !== cid || att.uploader_id !== uid) return { rowCount: 0, rows: [] };
      return { rowCount: 1, rows: [att] };
    }
    if (normalized.startsWith('SELECT status, message_id FROM message_attachments WHERE id = $1 FOR UPDATE')) {
      const [id] = params;
      const att = attachments.get(id);
      if (!att) return { rowCount: 0, rows: [] };
      return { rowCount: 1, rows: [{ status: att.status, message_id: att.message_id }] };
    }
    if (normalized.startsWith('SELECT id, conversation_id, kind, payload FROM messages WHERE sender_id = $1 AND client_message_id = $2')) {
      const [senderId, clientMessageId] = params;
      for (const m of messages.values()) {
        if (m.sender_id === senderId && m.client_message_id === clientMessageId) return { rowCount: 1, rows: [m] };
      }
      return { rowCount: 0, rows: [] };
    }
    if (normalized.startsWith('SELECT id, conversation_id, seq, sender_id, sender_role, client_message_id, kind, body, payload, moderation_status, created_at FROM messages WHERE id = $1')) {
      const [mid] = params;
      const m = messages.get(mid);
      if (!m) return { rowCount: 0, rows: [] };
      return { rowCount: 1, rows: [m] };
    }
    if (normalized.startsWith('SELECT id FROM message_attachments WHERE storage_cleaned_at IS NULL')) {
      const rows = [];
      for (const att of attachments.values()) {
        if (!att.storage_cleaned_at && (att.status === 'DELETED' || att.stale)) rows.push({ id: att.id });
      }
      return { rowCount: rows.length, rows };
    }
    if (normalized.startsWith('UPDATE message_attachments SET status = CASE WHEN')) {
      const att = attachments.get(params[0]);
      if (!att || att.storage_cleaned_at || (att.status !== 'DELETED' && !att.stale)) return { rowCount: 0, rows: [] };
      if (att.status === 'PENDING') att.status = 'DELETED';
      return { rowCount: 1, rows: [{ object_key: att.object_key, status: att.status }] };
    }
    if (normalized.startsWith('UPDATE message_attachments SET storage_cleaned_at = NOW()')) {
      const att = attachments.get(params[0]);
      if (att && att.status === params[1]) att.storage_cleaned_at = true;
      return { rowCount: 1, rows: [] };
    }
    if (normalized.includes('FROM messages WHERE sender_id=$1 AND client_message_id=$2')) {
      const [senderId, clientMessageId] = params;
      for (const m of messages.values()) {
        if (m.sender_id === senderId && m.client_message_id === clientMessageId) return { rowCount: 1, rows: [m] };
      }
      return { rowCount: 0, rows: [] };
    }
    if (normalized.startsWith('SELECT stage, context_type, event_reply_after_seq FROM conversations')) {
      return { rowCount: 1, rows: [{ stage: 'INQUIRY', context_type: 'SERVICE', event_reply_after_seq: 0 }] };
    }
    if (normalized.startsWith('UPDATE conversations SET last_message_seq = last_message_seq + 1')) {
      lastSeq += 1;
      return { rowCount: 1, rows: [{ last_message_seq: lastSeq }] };
    }
    if (normalized.startsWith('INSERT INTO messages')) {
      const [id, conversation_id, seq, sender_id, sender_role, client_message_id, kind, body, payload, original_body, moderation_status] = params;
      const msg = {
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
        is_flagged: false,
        created_at: new Date().toISOString(),
      };
      messages.set(id, msg);
      return { rowCount: 1, rows: [msg] };
    }
    if (normalized.startsWith('INSERT INTO outbox_events')) {
      return { rowCount: 1, rows: [] };
    }
    if (normalized.startsWith('UPDATE message_attachments SET status = \'ATTACHED\'')) {
      const [id, message_id, size_bytes] = params;
      const att = attachments.get(id);
      if (att && (!normalized.includes("status = 'PENDING'") || att.status === 'PENDING')) {
        att.status = 'ATTACHED';
        att.message_id = message_id;
        att.size_bytes = size_bytes;
        return { rowCount: 1, rows: [] };
      }
      return { rowCount: 0, rows: [] };
    }
    if (normalized.startsWith('UPDATE message_attachments SET status = \'DELETED\'')) {
      const [id] = params;
      const att = attachments.get(id);
      if (att && (!normalized.includes("status = 'PENDING'") || att.status === 'PENDING')) {
        att.status = 'DELETED';
        return { rowCount: 1, rows: [{ object_key: att.object_key }] };
      }
      return { rowCount: 0, rows: [] };
    }
    if (normalized.includes('FROM message_attachments a') && normalized.includes('LEFT JOIN messages m')) {
      const [id, cid] = params;
      const att = attachments.get(id);
      if (!att || att.conversation_id !== cid || att.status !== 'ATTACHED') return { rowCount: 0, rows: [] };
      const msg = messages.get(att.message_id);
      return { rowCount: 1, rows: [{ ...att, moderation_status: msg?.moderation_status || 'CLEAN' }] };
    }
    if (normalized.startsWith('SELECT id, sender_id FROM messages WHERE id = $1')) {
      const [mid, cid] = params;
      const msg = messages.get(mid);
      if (!msg || msg.conversation_id !== cid) return { rowCount: 0, rows: [] };
      return { rowCount: 1, rows: [msg] };
    }
    if (normalized.startsWith('SELECT id FROM message_reports WHERE message_id = $1 AND reporter_id = $2')) {
      const [mid, rid] = params;
      for (const r of reports.values()) {
        if (r.message_id === mid && r.reporter_id === rid && r.status === 'OPEN') return { rowCount: 1, rows: [r] };
      }
      return { rowCount: 0, rows: [] };
    }
    if (normalized.startsWith('INSERT INTO message_reports')) {
      const [id, conversation_id, message_id, reporter_id, reason] = params;
      const rep = { id, conversation_id, message_id, reporter_id, source: 'USER_REPORT', reason, status: 'OPEN', created_at: new Date().toISOString() };
      reports.set(id, rep);
      return { rowCount: 1, rows: [rep] };
    }
    if (normalized.startsWith('UPDATE messages SET is_flagged =')) {
      const mid = params[0];
      const msg = messages.get(mid);
      if (msg) msg.is_flagged = normalized.includes('true');
      return { rowCount: 1, rows: [] };
    }
    if (normalized.startsWith('INSERT INTO chat_audit_logs')) {
      auditLogs.push({ sql: normalized, params });
      return { rowCount: 1, rows: [] };
    }
    if (normalized.startsWith('INSERT INTO user_blocks')) {
      const [blocker, blocked, reason] = params;
      blocks.set(`${blocker}:${blocked}`, { blockedUserId: blocked, reason, createdAt: new Date().toISOString() });
      return { rowCount: 1, rows: [] };
    }
    if (normalized.startsWith('SELECT blocked_id AS "blockedUserId"')) {
      const [blocker] = params;
      const rows = [];
      for (const [k, v] of blocks.entries()) {
        if (k.startsWith(`${blocker}:`)) rows.push(v);
      }
      return { rowCount: rows.length, rows };
    }
    if (normalized.startsWith('DELETE FROM user_blocks')) {
      const [blocker, blocked] = params;
      blocks.delete(`${blocker}:${blocked}`);
      return { rowCount: 1, rows: [] };
    }
    if (normalized.includes('FROM message_reports r JOIN messages m')) {
      const [statusFilter] = params;
      const rows = [];
      for (const r of reports.values()) {
        if (statusFilter !== 'ALL' && r.status !== statusFilter) continue;
        const m = messages.get(r.message_id);
        rows.push({
          ...r,
          message_seq: m.seq,
          sender_id: m.sender_id,
          sender_role: m.sender_role,
          message_kind: m.kind,
          message_body: m.body,
          message_original_body: m.original_body,
          message_payload: m.payload,
          moderation_status: m.moderation_status,
          is_flagged: m.is_flagged,
          message_created_at: m.created_at,
          context_type: 'SERVICE',
          context_id: 'srv-1',
          conversation_title: 'Dịch vụ Âm thanh Ánh sáng',
          conversation_stage: 'INQUIRY',
        });
      }
      return { rowCount: rows.length, rows };
    }
    if (normalized.startsWith('UPDATE message_reports SET status = $2, resolved_by = $3')) {
      const [rid, status, actor] = params;
      const r = reports.get(rid);
      if (!r) return { rowCount: 0, rows: [] };
      r.status = status;
      r.resolved_by = actor;
      r.resolved_at = new Date().toISOString();
      r.reviewed_by = r.resolved_by;
      r.reviewed_at = r.resolved_at;
      return { rowCount: 1, rows: [r] };
    }
    if (normalized.startsWith('SELECT 1 FROM message_reports WHERE message_id = $1 AND status = \'OPEN\'')) {
      const [mid] = params;
      for (const r of reports.values()) {
        if (r.message_id === mid && r.status === 'OPEN') return { rowCount: 1, rows: [r] };
      }
      return { rowCount: 0, rows: [] };
    }
    if (normalized.startsWith('UPDATE messages SET original_body=COALESCE')) {
      const [mid, replacement, actor] = params;
      const msg = messages.get(mid);
      if (!msg || msg.moderation_status === 'REDACTED') return { rowCount: 0, rows: [] };
      msg.original_body = msg.original_body || msg.body;
      msg.body = replacement;
      msg.moderation_status = 'REDACTED';
      msg.redacted_by = actor;
      return { rowCount: 1, rows: [msg] };
    }
    if (normalized.startsWith('UPDATE conversations SET last_message_preview=$3')) {
      return { rowCount: 1, rows: [] };
    }
    if (normalized.startsWith('UPDATE message_reports SET status=\'RESOLVED\', resolved_by=$2')) {
      const [mid, actor] = params;
      for (const r of reports.values()) {
        if (r.message_id === mid && r.status === 'OPEN') {
          r.status = 'RESOLVED';
          r.resolved_by = actor;
          r.resolved_at = new Date().toISOString();
          r.reviewed_by = r.resolved_by;
          r.reviewed_at = r.resolved_at;
        }
      }
      return { rowCount: 1, rows: [] };
    }
    return { rowCount: 0, rows: [] };
  };

  const mockDatabase = {
    query: queryHandler,
    connect: async () => ({ query: queryHandler, release() {} }),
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
    '../src/domain/sendMessage',
    '../src/routes/moderationAndAttachmentRoutes',
    '../src/routes/conversationRoutes',
    '../src/app',
  ]) {
    delete require.cache[require.resolve(mod)];
  }
  t.after(() => {
    if (prevDep) require.cache[depPath] = prevDep;
    else delete require.cache[depPath];
  });

  const server = http.createServer(require('../src/app'));
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => server.close());
  const baseUrl = `http://127.0.0.1:${server.address().port}/api/v1/chat`;

  const makeToken = (uid, role) => new SignJWT({ userId: uid, role, typ: 'access' })
    .setProtectedHeader({ alg: 'RS256', kid: 'chat-test-key' })
    .setIssuer('chat-test-issuer')
    .setExpirationTime('10m')
    .sign(privateKey);

  const organizerToken = await makeToken(organizerId, 'ORGANIZER');
  const vendorToken = await makeToken(vendorId, 'VENDOR');
  const adminToken = await makeToken(adminId, 'ADMIN');

  async function request(method, path, token, body) {
    const res = await fetch(`${baseUrl}${path}`, {
      method,
      headers: {
        Authorization: `Bearer ${token}`,
        ...(body ? { 'Content-Type': 'application/json' } : {}),
      },
      body: body ? JSON.stringify(body) : undefined,
    });
    return { status: res.status, body: await res.json() };
  }

  // 1. Reject unsupported MIME type and oversized file
  const badMime = await request('POST', `/conversations/${convId}/attachments/presign`, organizerToken, {
    fileName: 'malware.exe',
    mimeType: 'application/x-msdownload',
    sizeBytes: 1024,
  });
  assert.equal(badMime.status, 400);
  assert.equal(badMime.body.code, 'UNSUPPORTED_FILE_TYPE');

  const tooLarge = await request('POST', `/conversations/${convId}/attachments/presign`, organizerToken, {
    fileName: 'huge.pdf',
    mimeType: 'application/pdf',
    sizeBytes: MAX_ATTACHMENT_SIZE_BYTES + 1,
  });
  assert.equal(tooLarge.status, 400);
  assert.equal(tooLarge.body.code, 'FILE_TOO_LARGE');

  // 2. Presign & complete valid attachment
  const presigned = await request('POST', `/conversations/${convId}/attachments/presign`, organizerToken, {
    fileName: 'bao-gia.pdf',
    mimeType: 'application/pdf',
    sizeBytes: 24500,
  });
  assert.equal(presigned.status, 201);
  assert.ok(presigned.body.attachmentId);
  assert.match(presigned.body.uploadUrl, /prestige-chat-attachments/);

  // Complete before uploading -> 400 ATTACHMENT_NOT_UPLOADED
  const prematureComplete = await request('POST', `/conversations/${convId}/attachments/complete`, organizerToken, {
    attachmentId: presigned.body.attachmentId,
    clientMessageId: randomUUID(),
    caption: 'Gửi báo giá chi tiết',
  });
  assert.equal(prematureComplete.status, 400);
  assert.equal(prematureComplete.body.code, 'ATTACHMENT_NOT_UPLOADED');

  // Empty 0-byte upload -> 400 INVALID_ATTACHMENT_SIZE
  const emptyPresign = await request('POST', `/conversations/${convId}/attachments/presign`, organizerToken, {
    fileName: 'empty.pdf',
    mimeType: 'application/pdf',
    sizeBytes: 1024,
  });
  uploadedObjects.set(toStagingObjectKey(emptyPresign.body.objectKey), { sizeBytes: 0, mimeType: 'application/pdf' });
  const emptyComplete = await request('POST', `/conversations/${convId}/attachments/complete`, organizerToken, {
    attachmentId: emptyPresign.body.attachmentId,
    clientMessageId: randomUUID(),
  });
  assert.equal(emptyComplete.status, 400);
  assert.equal(emptyComplete.body.code, 'INVALID_ATTACHMENT_SIZE');

  // Disallowed actual MIME uploaded -> 400 UNSUPPORTED_FILE_TYPE
  const spoofedDisallowedPresign = await request('POST', `/conversations/${convId}/attachments/presign`, organizerToken, {
    fileName: 'disguised.pdf',
    mimeType: 'application/pdf',
    sizeBytes: 2048,
  });
  uploadedObjects.set(toStagingObjectKey(spoofedDisallowedPresign.body.objectKey), {
    sizeBytes: 2048,
    mimeType: 'application/x-msdownload',
  });
  const spoofedDisallowedComplete = await request('POST', `/conversations/${convId}/attachments/complete`, organizerToken, {
    attachmentId: spoofedDisallowedPresign.body.attachmentId,
    clientMessageId: randomUUID(),
  });
  assert.equal(spoofedDisallowedComplete.status, 400);
  assert.equal(spoofedDisallowedComplete.body.code, 'UNSUPPORTED_FILE_TYPE');

  // Allowed but mismatched actual MIME uploaded -> 400 ATTACHMENT_MIME_MISMATCH
  const spoofedMismatchPresign = await request('POST', `/conversations/${convId}/attachments/presign`, organizerToken, {
    fileName: 'mismatch.pdf',
    mimeType: 'application/pdf',
    sizeBytes: 2048,
  });
  uploadedObjects.set(toStagingObjectKey(spoofedMismatchPresign.body.objectKey), {
    sizeBytes: 2048,
    mimeType: 'image/png',
  });
  const spoofedMismatchComplete = await request('POST', `/conversations/${convId}/attachments/complete`, organizerToken, {
    attachmentId: spoofedMismatchPresign.body.attachmentId,
    clientMessageId: randomUUID(),
  });
  assert.equal(spoofedMismatchComplete.status, 400);
  assert.equal(spoofedMismatchComplete.body.code, 'ATTACHMENT_MIME_MISMATCH');

  // Simulate upload to MinIO staging key and complete (promotes to immutable final key)
  const stagingKey = toStagingObjectKey(presigned.body.objectKey);
  uploadedObjects.set(stagingKey, { sizeBytes: 24500, mimeType: 'application/pdf', etag: '"sha256-file-a"', content: 'FILE_A' });
  const completed = await request('POST', `/conversations/${convId}/attachments/complete`, organizerToken, {
    attachmentId: presigned.body.attachmentId,
    clientMessageId: randomUUID(),
    caption: 'Gửi báo giá chi tiết',
  });
  assert.equal(completed.status, 201);
  assert.equal(completed.body.message.kind, 'ATTACHMENT');
  assert.equal(completed.body.message.payload.fileName, 'bao-gia.pdf');
  assert.equal(completed.body.message.payload.etag, '"sha256-file-a"');
  assert.match(completed.body.message.payload.downloadUrl, /sig=get/);
  assert.equal(uploadedObjects.has(stagingKey), true);
  assert.equal(uploadedObjects.get(presigned.body.objectKey)?.content, 'FILE_A');

  const messageClientMsgId = completed.body.message.client_message_id;
  assert.ok(messageClientMsgId);

  // Idempotent retry of complete with the SAME clientMessageId -> 200 with existing message
  const idempotentComplete = await request('POST', `/conversations/${convId}/attachments/complete`, organizerToken, {
    attachmentId: presigned.body.attachmentId,
    clientMessageId: messageClientMsgId,
    caption: 'Gửi báo giá chi tiết',
  });
  assert.equal(idempotentComplete.status, 200);
  assert.equal(idempotentComplete.body.message.id, completed.body.message.id);

  // Second complete with a DIFFERENT clientMessageId -> 409 INVALID_ATTACHMENT_STATE
  const duplicateCompleteDiffId = await request('POST', `/conversations/${convId}/attachments/complete`, organizerToken, {
    attachmentId: presigned.body.attachmentId,
    clientMessageId: randomUUID(),
  });
  assert.equal(duplicateCompleteDiffId.status, 409);
  assert.equal(duplicateCompleteDiffId.body.code, 'INVALID_ATTACHMENT_STATE');

  // Complete attempting to reuse a clientMessageId from a different message -> 409 IDEMPOTENCY_CONFLICT
  const textClientMsgId = randomUUID();
  const textMsg = await request('POST', `/conversations/${convId}/messages`, organizerToken, {
    clientMessageId: textClientMsgId,
    kind: 'TEXT',
    body: 'Tin nhắn văn bản',
  });
  assert.equal(textMsg.status, 201);

  const stalePresign = await request('POST', `/conversations/${convId}/attachments/presign`, organizerToken, {
    fileName: 'another.pdf',
    mimeType: 'application/pdf',
    sizeBytes: 1024,
  });
  uploadedObjects.set(toStagingObjectKey(stalePresign.body.objectKey), { sizeBytes: 1024, mimeType: 'application/pdf' });
  const conflictComplete = await request('POST', `/conversations/${convId}/attachments/complete`, organizerToken, {
    attachmentId: stalePresign.body.attachmentId,
    clientMessageId: textClientMsgId,
  });
  assert.equal(conflictComplete.status, 409);
  assert.equal(conflictComplete.body.code, 'IDEMPOTENCY_CONFLICT');

  // A COMMIT may have succeeded even if its acknowledgement is lost.
  const uncertain = await request('POST', `/conversations/${convId}/attachments/presign`, organizerToken, {
    fileName: 'uncertain.pdf', mimeType: 'application/pdf', sizeBytes: 10,
  });
  uploadedObjects.set(toStagingObjectKey(uncertain.body.objectKey), { sizeBytes: 10, mimeType: 'application/pdf', content: 'evidence' });
  const uncertainClientId = randomUUID();
  loseCommitReply = true;
  const lostReply = await request('POST', `/conversations/${convId}/attachments/complete`, organizerToken, {
    attachmentId: uncertain.body.attachmentId, clientMessageId: uncertainClientId,
  });
  assert.equal(lostReply.status, 500);
  assert.equal(uploadedObjects.get(uncertain.body.objectKey)?.content, 'evidence');
  const retried = await request('POST', `/conversations/${convId}/attachments/complete`, organizerToken, {
    attachmentId: uncertain.body.attachmentId, clientMessageId: uncertainClientId,
  });
  assert.equal(retried.status, 200);

  // Verify lifecycleWorker sweep: deletes staging file for stale PENDING attachments,
  // but NEVER deletes final active files of ATTACHED messages!
  const { sweepPendingAttachments } = require('../src/integration/lifecycleWorker');
  attachments.get(stalePresign.body.attachmentId).stale = true;
  assert.equal(uploadedObjects.has(toStagingObjectKey(stalePresign.body.objectKey)), true);
  assert.equal(uploadedObjects.has(presigned.body.objectKey), true);

  failDeleteKey = toStagingObjectKey(stalePresign.body.objectKey);
  await sweepPendingAttachments();
  assert.equal(attachments.get(stalePresign.body.attachmentId).storage_cleaned_at, undefined);
  assert.equal(uploadedObjects.has(failDeleteKey), true);
  failDeleteKey = null;
  const sweepResult = await sweepPendingAttachments();
  assert.equal(sweepResult.deleted, 1);
  assert.equal(uploadedObjects.has(toStagingObjectKey(stalePresign.body.objectKey)), false);
  assert.equal(uploadedObjects.has(presigned.body.objectKey), true);
  assert.equal(uploadedObjects.get(presigned.body.objectKey)?.content, 'FILE_A');

  // Simulate attacker re-using the old presigned PUT URL to upload FILE_B to stagingKey after complete:
  // Final evidence object at presigned.body.objectKey must remain untouched (FILE_A)!
  uploadedObjects.set(stagingKey, { sizeBytes: 99999, mimeType: 'application/pdf', etag: '"sha256-file-b"', content: 'FILE_B_TAMPERED' });
  assert.equal(uploadedObjects.get(presigned.body.objectKey)?.content, 'FILE_A');

  // 3. Report message & Admin moderation queue
  const messageId = completed.body.message.id;
  const attachmentId = presigned.body.attachmentId;

  // Issue 5 verification: Admin (not a participant) cannot download attachment before report is filed
  const adminPreReportUrl = await request('GET', `/conversations/${convId}/attachments/${attachmentId}/url`, adminToken);
  assert.equal(adminPreReportUrl.status, 403);
  assert.equal(adminPreReportUrl.body.code, 'FORBIDDEN');

  // Participant CAN download attachment
  const organizerUrl = await request('GET', `/conversations/${convId}/attachments/${attachmentId}/url`, organizerToken);
  assert.equal(organizerUrl.status, 200);
  assert.match(organizerUrl.body.downloadUrl, /sig=get/);

  const ownReport = await request('POST', `/conversations/${convId}/messages/${messageId}/report`, organizerToken, {
    reason: 'Tự báo cáo tin nhắn',
  });
  assert.equal(ownReport.status, 400);
  assert.equal(ownReport.body.code, 'CANNOT_REPORT_OWN_MESSAGE');

  const vendorReport = await request('POST', `/conversations/${convId}/messages/${messageId}/report`, vendorToken, {
    reason: 'Tệp đính kèm chứa thông tin spam quảng cáo trái phép',
  });
  assert.equal(vendorReport.status, 201);
  assert.equal(vendorReport.body.status, 'OPEN');
  const reportId = vendorReport.body.reportId;

  // Now that report exists, Admin CAN get attachment URL, and audit log is recorded
  const adminPostReportUrl = await request('GET', `/conversations/${convId}/attachments/${attachmentId}/url`, adminToken);
  assert.equal(adminPostReportUrl.status, 200);
  assert.match(adminPostReportUrl.body.downloadUrl, /sig=get/);
  assert.ok(auditLogs.some(log => log.sql.includes('ADMIN_READ_ATTACHMENT') && log.params.includes(attachmentId)));

  // Admin lists reports: must NOT expose raw original_body or downloadUrl in bulk list
  const adminReports = await request('GET', '/admin/reports?status=OPEN', adminToken);
  assert.equal(adminReports.status, 200);
  assert.equal(adminReports.body.reports.length, 1);
  assert.equal(adminReports.body.reports[0].message_id, messageId);
  assert.equal(adminReports.body.reports[0].original_body, undefined);
  assert.equal(adminReports.body.reports[0].message_payload?.downloadUrl, undefined);
  assert.ok(auditLogs.some(log => log.sql.includes('ADMIN_LIST_REPORTS')));

  // Admin explicitly inspects report: returns originalBody & downloadUrl, writes audit log
  const inspectRes = await request('POST', `/admin/reports/${reportId}/inspect`, adminToken);
  assert.equal(inspectRes.status, 200);
  assert.ok(inspectRes.body.downloadUrl);
  assert.match(inspectRes.body.downloadUrl, /sig=get/);
  assert.ok(auditLogs.some(log => log.sql.includes('ADMIN_READ_ORIGINAL_CONTENT') && log.params.includes(reportId)));

  // Admin redacts message -> resolves open report
  const redacted = await request('POST', `/admin/messages/${messageId}/redact`, adminToken, {
    reason: 'Xác nhận tệp tin vi phạm quy định cộng đồng',
  });
  assert.equal(redacted.status, 200);
  assert.equal(reports.get(vendorReport.body.reportId).status, 'RESOLVED');

  // 4. User Block & Unblock
  const blockRes = await request('POST', '/users/block', vendorToken, {
    blockedUserId: organizerId,
    reason: 'Làm phiền liên tục',
  });
  assert.equal(blockRes.status, 200);
  assert.equal(blockRes.body.blocked, true);

  const blockedSend = await request('POST', `/conversations/${convId}/messages`, organizerToken, {
    clientMessageId: randomUUID(),
    kind: 'TEXT',
    body: 'Xin chào',
  });
  assert.equal(blockedSend.status, 403);
  assert.equal(blockedSend.body.code, 'USER_BLOCKED');

  const unblockRes = await request('DELETE', `/users/block/${organizerId}`, vendorToken);
  assert.equal(unblockRes.status, 200);
  assert.equal(unblockRes.body.blocked, false);
});
