const { randomUUID } = require('node:crypto');
const { database } = require('../config/dependencies');
const {
  MAX_ATTACHMENT_SIZE_BYTES,
  isAllowedMimeType,
  sanitizeFileName,
  toStagingObjectKey,
  getStorageAdapter,
} = require('../storage/s3Storage');

async function enrichAttachmentMessage(message) {
  if (!message || message.kind !== 'ATTACHMENT' || !message.payload || typeof message.payload !== 'object') {
    return message;
  }
  if (message.moderation_status === 'REDACTED') {
    return {
      ...message,
      payload: {
        fileName: message.payload.fileName,
        mimeType: message.payload.mimeType,
        sizeBytes: message.payload.sizeBytes,
        redacted: true,
      },
    };
  }
  if (!message.payload.objectKey) return message;
  const { downloadUrl, expiresInSeconds } = await getStorageAdapter().createPresignedGetUrl({
    objectKey: message.payload.objectKey,
    fileName: message.payload.fileName,
    mimeType: message.payload.mimeType,
  });
  return {
    ...message,
    payload: {
      ...message.payload,
      downloadUrl,
      expiresInSeconds,
    },
  };
}

function requireAdmin(req, fail) {
  if (!['ADMIN', 'ROLE_ADMIN'].includes(String(req.auth?.role || '').toUpperCase())) {
    throw fail(403, 'FORBIDDEN', 'Admin role required');
  }
}

async function resolveBookingMasking(conversation, actor, role, fail) {
  if (conversation.context_type !== 'BOOKING') return true;
  try {
    const { verifyContext } = require('../integration/marketplaceClient');
    const context = await verifyContext({
      contextType: 'BOOKING',
      contextId: conversation.context_id,
      requesterId: actor,
      requesterRole: role || '',
    });
    if (context.organizerId !== conversation.organizer_id || context.vendorId !== conversation.vendor_id) {
      throw fail(403, 'FORBIDDEN', 'Booking participants changed');
    }
    return context.contactUnlocked !== true;
  } catch (error) {
    if (error.status !== 503) throw error;
    return true;
  }
}

function registerAttachmentAndModerationRoutes(router, {
  asyncRoute,
  userId,
  conversationId,
  requireParticipant,
  positiveInteger,
  uuidPattern,
  fail,
  publish,
  publishUpdate,
}) {
  router.post('/conversations/:id/attachments/presign', asyncRoute(async (req, res) => {
    const id = conversationId(req);
    const actor = userId(req);
    const conversation = await requireParticipant(database, id, actor);
    if (conversation.stage === 'ARCHIVED') {
      throw fail(409, 'CONVERSATION_ARCHIVED', 'Conversation is archived');
    }
    const blocked = await database.query(`SELECT 1 FROM user_blocks b
      JOIN conversation_participants p ON p.conversation_id = $1 AND p.left_at IS NULL AND p.user_id <> $2
      WHERE (b.blocker_id = $2 AND b.blocked_id = p.user_id)
         OR (b.blocker_id = p.user_id AND b.blocked_id = $2)
      LIMIT 1`, [id, actor]);
    if (blocked.rowCount) {
      throw fail(403, 'USER_BLOCKED', 'Cannot upload attachment because a block is active between participants');
    }

    const { fileName, mimeType, sizeBytes } = req.body || {};
    if (typeof fileName !== 'string' || !fileName.trim() || fileName.length > 255) {
      throw fail(400, 'INVALID_REQUEST', 'Invalid fileName');
    }
    const normalizedMime = typeof mimeType === 'string' ? mimeType.trim().toLowerCase() : '';
    if (!isAllowedMimeType(normalizedMime)) {
      throw fail(400, 'UNSUPPORTED_FILE_TYPE', 'Unsupported attachment MIME type');
    }
    const numericSize = Number(sizeBytes);
    if (!Number.isSafeInteger(numericSize) || numericSize < 1) {
      throw fail(400, 'INVALID_REQUEST', 'Invalid sizeBytes');
    }
    if (numericSize > MAX_ATTACHMENT_SIZE_BYTES) {
      throw fail(400, 'FILE_TOO_LARGE', `Attachment exceeds maximum size of ${MAX_ATTACHMENT_SIZE_BYTES} bytes`);
    }

    const storage = getStorageAdapter();
    await storage.ensureBucketExists();

    const attachmentId = randomUUID();
    const safeFileName = sanitizeFileName(fileName);
    const objectKey = `chat/${id}/${attachmentId}`;

    await database.query(`INSERT INTO message_attachments
      (id, conversation_id, uploader_id, object_key, file_name, mime_type, size_bytes, status)
      VALUES ($1, $2, $3, $4, $5, $6, $7, 'PENDING')`,
    [attachmentId, id, actor, objectKey, safeFileName, normalizedMime, numericSize]);

    const { uploadUrl, expiresInSeconds } = await storage.createPresignedPutUrl({
      objectKey,
      mimeType: normalizedMime,
    });

    res.status(201).json({
      attachmentId,
      objectKey,
      fileName: safeFileName,
      mimeType: normalizedMime,
      sizeBytes: numericSize,
      uploadUrl,
      expiresInSeconds,
    });
  }));

  router.post('/conversations/:id/attachments/complete', asyncRoute(async (req, res) => {
    const id = conversationId(req);
    const actor = userId(req);
    const { attachmentId, clientMessageId, caption } = req.body || {};
    if (!uuidPattern.test(attachmentId || '')) {
      throw fail(400, 'INVALID_REQUEST', 'Invalid attachmentId');
    }
    if (typeof clientMessageId !== 'string' || !clientMessageId.trim() || clientMessageId.length > 64) {
      throw fail(400, 'INVALID_REQUEST', 'Invalid clientMessageId');
    }
    if (caption !== undefined && caption !== null && (typeof caption !== 'string' || caption.length > 5000)) {
      throw fail(400, 'INVALID_REQUEST', 'Invalid caption');
    }

    const normalizedClientMessageId = clientMessageId.trim();
    const conversation = await requireParticipant(database, id, actor);
    const shouldMask = await resolveBookingMasking(conversation, actor, req.auth.role, fail);
    const storage = getStorageAdapter();
    const { sendMessageInTransaction } = require('../domain/sendMessage');

    const client = await database.connect();
    let result;
    let committed = false;
    try {
      await client.query('BEGIN');
      await client.query('SELECT pg_advisory_xact_lock(hashtextextended($1, 0))', [`chat-sender:${actor}`]);

      const attachmentResult = await client.query(
        `SELECT * FROM message_attachments
         WHERE id = $1 AND conversation_id = $2 AND uploader_id = $3
         FOR UPDATE`,
        [attachmentId, id, actor]
      );
      if (!attachmentResult.rowCount) {
        throw fail(404, 'ATTACHMENT_NOT_FOUND', 'Attachment not found');
      }
      const attachment = attachmentResult.rows[0];

      if (attachment.status === 'ATTACHED' && attachment.message_id) {
        const existing = await client.query(
          `SELECT id, conversation_id, seq, sender_id, sender_role, client_message_id,
                  kind, body, payload, moderation_status, created_at
           FROM messages WHERE id = $1`,
          [attachment.message_id]
        );
        if (existing.rowCount) {
          if (existing.rows[0].client_message_id !== normalizedClientMessageId) {
            throw fail(409, 'INVALID_ATTACHMENT_STATE', 'Attachment has already been completed');
          }
          const existingAutoAway = await client.query(
            `SELECT id, conversation_id, seq, sender_id, sender_role, client_message_id,
                    kind, body, payload, moderation_status, created_at
             FROM messages WHERE conversation_id = $1 AND client_message_id = $2 LIMIT 1`,
            [id, `auto-away:${existing.rows[0].id}`]
          );
          await client.query('COMMIT');
          committed = true;
          return res.status(200).json({
            message: await enrichAttachmentMessage(existing.rows[0]),
            ...(existingAutoAway.rowCount ? { autoAwayMessage: existingAutoAway.rows[0] } : {}),
          });
        }
      }
      if (attachment.status !== 'PENDING') {
        throw fail(409, 'INVALID_ATTACHMENT_STATE', 'Attachment cannot be completed');
      }

      const existingMsgByClientKey = await client.query(
        'SELECT id, conversation_id, kind, payload FROM messages WHERE sender_id = $1 AND client_message_id = $2',
        [actor, normalizedClientMessageId]
      );
      if (existingMsgByClientKey.rowCount) {
        const prev = existingMsgByClientKey.rows[0];
        if (
          prev.conversation_id !== id ||
          prev.kind !== 'ATTACHMENT' ||
          prev.payload?.attachmentId !== attachmentId
        ) {
          throw fail(409, 'IDEMPOTENCY_CONFLICT', 'Client message id is already in use');
        }
      }

      const stagingKey = toStagingObjectKey(attachment.object_key);
      const head = await storage.headObject(stagingKey);
      if (!head.exists) {
        throw fail(400, 'ATTACHMENT_NOT_UPLOADED', 'Attachment has not been uploaded to object storage');
      }

      const actualSize = Number(head.contentLength ?? head.sizeBytes);
      const expectedSize = Number(attachment.size_bytes);
      const actualMime = String(head.contentType || head.mimeType || '')
        .split(';')[0]
        .trim()
        .toLowerCase();
      const expectedMime = String(attachment.mime_type || '').trim().toLowerCase();

      const rejectInvalidStagingObject = async (code, message) => {
        await client.query("UPDATE message_attachments SET status = 'DELETED' WHERE id = $1", [attachmentId]);
        await client.query('COMMIT');
        committed = true;
        throw fail(400, code, message);
      };

      if (!Number.isSafeInteger(actualSize) || actualSize < 1) {
        await rejectInvalidStagingObject('INVALID_ATTACHMENT_SIZE', 'Uploaded attachment cannot be empty');
      }
      if (actualSize > MAX_ATTACHMENT_SIZE_BYTES) {
        await rejectInvalidStagingObject(
          'FILE_TOO_LARGE',
          `Uploaded file exceeds maximum size of ${MAX_ATTACHMENT_SIZE_BYTES} bytes`
        );
      }
      if (actualSize !== expectedSize) {
        await rejectInvalidStagingObject(
          'ATTACHMENT_SIZE_MISMATCH',
          'Uploaded file size does not match declared sizeBytes'
        );
      }
      if (!isAllowedMimeType(actualMime)) {
        await rejectInvalidStagingObject('UNSUPPORTED_FILE_TYPE', 'Uploaded object MIME type is not allowed');
      }
      if (actualMime !== expectedMime) {
        await rejectInvalidStagingObject(
          'ATTACHMENT_MIME_MISMATCH',
          'Uploaded object MIME type does not match declared mimeType'
        );
      }

      const payload = {
        attachmentId: attachment.id,
        objectKey: attachment.object_key,
        fileName: attachment.file_name,
        mimeType: actualMime,
        sizeBytes: actualSize,
        ...(head.etag ? { etag: head.etag } : {}),
      };

      await storage.promoteStagingObject(attachment.object_key, {
        expectedEtag: head.etag, expectedSize: actualSize, expectedMime: actualMime,
      });

      result = await sendMessageInTransaction(client, {
        conversationId: id,
        actor,
        clientMessageId: normalizedClientMessageId,
        body: typeof caption === 'string' ? caption.trim() : '',
        kind: 'ATTACHMENT',
        payload,
        shouldMask,
        correlationId: req.correlationId,
      });

      const updatedAtt = await client.query(
        `UPDATE message_attachments
         SET status = 'ATTACHED', message_id = $2, size_bytes = $3, completed_at = NOW()
         WHERE id = $1 AND status = 'PENDING'`,
        [attachmentId, result.message.id, actualSize]
      );
      if (!updatedAtt.rowCount) {
        throw fail(409, 'INVALID_ATTACHMENT_STATE', 'Attachment status changed concurrently');
      }

      await client.query('COMMIT');
      committed = true;
    } catch (error) {
      if (!committed) {
        await client.query('ROLLBACK').catch(() => {});
      }
      throw error;
    } finally {
      client.release();
    }

    const enrichedMessage = await enrichAttachmentMessage(result.message);
    if (result.created) {
      publish(id, 'message:new', { message: enrichedMessage }, actor);
      if (result.autoAwayMessage) {
        publish(id, 'message:new', { message: result.autoAwayMessage });
      }
      publishUpdate(id);
    }
    res.status(result.created ? 201 : 200).json({
      message: enrichedMessage,
      ...(result.autoAwayMessage ? { autoAwayMessage: result.autoAwayMessage } : {}),
      ...(result.warningCode ? { warningCode: result.warningCode } : {}),
    });
  }));

  router.get('/conversations/:id/attachments/:attachmentId/url', asyncRoute(async (req, res) => {
    const id = conversationId(req);
    const actor = userId(req);
    const attachmentId = req.params.attachmentId;
    if (!uuidPattern.test(attachmentId || '')) {
      throw fail(400, 'INVALID_REQUEST', 'Invalid attachmentId');
    }
    const isAdmin = ['ADMIN', 'ROLE_ADMIN'].includes(String(req.auth?.role || '').toUpperCase());
    let isParticipant = false;
    const participantCheck = await database.query(
      'SELECT 1 FROM conversation_participants WHERE conversation_id = $1 AND user_id = $2 AND left_at IS NULL',
      [id, actor]
    );
    if (participantCheck.rowCount) {
      isParticipant = true;
    }

    if (!isParticipant) {
      if (!isAdmin) {
        throw fail(403, 'FORBIDDEN', 'Not a participant of this conversation');
      }
      // For Admin who is NOT a participant: only allowed if attachment is linked to a reported message!
      const reportCheck = await database.query(`
        SELECT r.id, r.message_id
        FROM message_reports r
        JOIN message_attachments a ON a.message_id = r.message_id
        WHERE a.id = $1 AND a.conversation_id = $2
        LIMIT 1
      `, [attachmentId, id]);
      if (!reportCheck.rowCount) {
        throw fail(403, 'FORBIDDEN', 'Admins can only access attachments associated with reported messages');
      }
    }

    const result = await database.query(`SELECT a.id, a.message_id, a.object_key, a.file_name, a.mime_type, a.size_bytes, m.moderation_status
      FROM message_attachments a
      LEFT JOIN messages m ON m.id = a.message_id
      WHERE a.id = $1 AND a.conversation_id = $2 AND a.status = 'ATTACHED'`, [attachmentId, id]);
    if (!result.rowCount) {
      throw fail(404, 'ATTACHMENT_NOT_FOUND', 'Attachment not found');
    }
    const attachment = result.rows[0];
    if (attachment.moderation_status === 'REDACTED' && !isAdmin) {
      throw fail(403, 'ATTACHMENT_REDACTED', 'Attachment has been redacted by moderator');
    }

    if (isAdmin) {
      await database.query(`INSERT INTO chat_audit_logs
        (id, actor_id, actor_role, action, target_type, target_id, metadata, correlation_id)
        VALUES ($1, $2, 'ADMIN', 'ADMIN_READ_ATTACHMENT', 'ATTACHMENT', $3, $4, $5)`,
      [
        randomUUID(),
        actor,
        attachmentId,
        JSON.stringify({ conversationId: id, messageId: attachment.message_id, isParticipant }),
        req.correlationId,
      ]);
    }

    const { downloadUrl, expiresInSeconds } = await getStorageAdapter().createPresignedGetUrl({
      objectKey: attachment.object_key,
      fileName: attachment.file_name,
      mimeType: attachment.mime_type,
    });
    res.json({
      attachmentId: attachment.id,
      fileName: attachment.file_name,
      mimeType: attachment.mime_type,
      sizeBytes: Number(attachment.size_bytes),
      downloadUrl,
      expiresInSeconds,
    });
  }));

  router.post('/conversations/:id/messages/:messageId/report', asyncRoute(async (req, res) => {
    const id = conversationId(req);
    const actor = userId(req);
    const messageId = req.params.messageId;
    if (!uuidPattern.test(messageId || '')) {
      throw fail(400, 'INVALID_REQUEST', 'Invalid message id');
    }
    const reason = req.body?.reason;
    if (typeof reason !== 'string' || reason.trim().length < 5 || reason.length > 2000) {
      throw fail(400, 'INVALID_REQUEST', 'Reason must contain between 5 and 2000 characters');
    }
    const conversation = await requireParticipant(database, id, actor);
    const messageResult = await database.query(`SELECT id, sender_id FROM messages
      WHERE id = $1 AND conversation_id = $2`, [messageId, id]);
    if (!messageResult.rowCount) {
      throw fail(404, 'MESSAGE_NOT_FOUND', 'Message not found in this conversation');
    }
    if (messageResult.rows[0].sender_id === actor) {
      throw fail(400, 'CANNOT_REPORT_OWN_MESSAGE', 'Cannot report your own message');
    }

    const existing = await database.query(`SELECT id FROM message_reports
      WHERE message_id = $1 AND reporter_id = $2 AND status = 'OPEN' LIMIT 1`, [messageId, actor]);
    if (existing.rowCount) {
      throw fail(409, 'ALREADY_REPORTED', 'You have already reported this message');
    }

    const reportId = randomUUID();
    const client = await database.connect();
    try {
      await client.query('BEGIN');
      await client.query(`INSERT INTO message_reports
        (id, conversation_id, message_id, reporter_id, source, reason, status)
        VALUES ($1, $2, $3, $4, 'USER_REPORT', $5, 'OPEN')`,
      [reportId, id, messageId, actor, reason.trim()]);
      await client.query('UPDATE messages SET is_flagged = true WHERE id = $1', [messageId]);
      await client.query(`INSERT INTO chat_audit_logs
        (id, actor_id, actor_role, action, target_type, target_id, metadata, correlation_id)
        VALUES ($1, $2, $3, 'MESSAGE_REPORTED', 'MESSAGE', $4, $5, $6)`,
      [randomUUID(), actor, conversation.participant_role, messageId, JSON.stringify({ reportId, reason: reason.trim() }), req.correlationId]);
      await client.query('COMMIT');
    } catch (error) {
      await client.query('ROLLBACK');
      throw error;
    } finally {
      client.release();
    }

    res.status(201).json({ reportId, messageId, status: 'OPEN' });
  }));

  router.get('/users/blocks', asyncRoute(async (req, res) => {
    const actor = userId(req);
    const result = await database.query(`SELECT blocked_id AS "blockedUserId", reason, created_at AS "createdAt"
      FROM user_blocks WHERE blocker_id = $1 ORDER BY created_at DESC`, [actor]);
    res.json({ blocks: result.rows });
  }));

  router.post('/users/block', asyncRoute(async (req, res) => {
    const actor = userId(req);
    const { blockedUserId, reason } = req.body || {};
    if (typeof blockedUserId !== 'string' || !blockedUserId.trim() || blockedUserId.length > 64) {
      throw fail(400, 'INVALID_REQUEST', 'Invalid blockedUserId');
    }
    const targetId = blockedUserId.trim();
    if (targetId === actor) {
      throw fail(400, 'INVALID_REQUEST', 'Cannot block yourself');
    }
    if (reason !== undefined && reason !== null && (typeof reason !== 'string' || reason.length > 500)) {
      throw fail(400, 'INVALID_REQUEST', 'Invalid block reason');
    }
    const normalizedReason = typeof reason === 'string' && reason.trim() ? reason.trim() : null;

    await database.query(`INSERT INTO user_blocks (blocker_id, blocked_id, reason)
      VALUES ($1, $2, $3)
      ON CONFLICT (blocker_id, blocked_id) DO UPDATE SET reason = EXCLUDED.reason`,
    [actor, targetId, normalizedReason]);

    await database.query(`INSERT INTO chat_audit_logs
      (id, actor_id, actor_role, action, target_type, target_id, metadata, correlation_id)
      VALUES ($1, $2, $3, 'USER_BLOCKED', 'USER', $4, $5, $6)`,
    [randomUUID(), actor, String(req.auth?.role || 'USER').slice(0, 32), targetId, JSON.stringify({ reason: normalizedReason }), req.correlationId]);

    res.json({ blockedUserId: targetId, blocked: true });
  }));

  router.delete('/users/block/:blockedUserId', asyncRoute(async (req, res) => {
    const actor = userId(req);
    const targetId = (req.params.blockedUserId || '').trim();
    if (!targetId || targetId.length > 64) {
      throw fail(400, 'INVALID_REQUEST', 'Invalid blockedUserId');
    }
    await database.query('DELETE FROM user_blocks WHERE blocker_id = $1 AND blocked_id = $2', [actor, targetId]);
    await database.query(`INSERT INTO chat_audit_logs
      (id, actor_id, actor_role, action, target_type, target_id, correlation_id)
      VALUES ($1, $2, $3, 'USER_UNBLOCKED', 'USER', $4, $5)`,
    [randomUUID(), actor, String(req.auth?.role || 'USER').slice(0, 32), targetId, req.correlationId]);

    res.json({ blockedUserId: targetId, blocked: false });
  }));

  router.get('/admin/reports', asyncRoute(async (req, res) => {
    const actor = userId(req);
    requireAdmin(req, fail);
    const statusFilter = String(req.query.status || 'OPEN').toUpperCase();
    if (!['OPEN', 'RESOLVED', 'DISMISSED', 'ALL'].includes(statusFilter)) {
      throw fail(400, 'INVALID_REQUEST', 'Invalid report status filter');
    }
    const limit = positiveInteger(req.query.limit, 'limit', 50, 100);
    const result = await database.query(`SELECT
        r.id,
        r.conversation_id,
        r.message_id,
        r.reporter_id,
        r.source,
        r.reason,
        r.status,
        r.resolved_by,
        r.resolved_at,
        r.resolved_by AS reviewed_by,
        r.resolved_at AS reviewed_at,
        r.created_at,
        m.seq AS message_seq,
        m.sender_id,
        m.sender_role,
        m.kind AS message_kind,
        m.body AS message_body,
        (m.original_body IS NOT NULL) AS has_original_body,
        m.payload AS message_payload,
        m.moderation_status,
        m.is_flagged,
        m.created_at AS message_created_at,
        c.context_type,
        c.context_id,
        c.title AS conversation_title,
        c.stage AS conversation_stage,
        (SELECT display_name FROM conversation_participants cp
          WHERE cp.conversation_id = c.id AND cp.user_id = m.sender_id LIMIT 1) AS sender_display_name,
        (SELECT display_name FROM conversation_participants cp
          WHERE cp.conversation_id = c.id AND cp.user_id = r.reporter_id LIMIT 1) AS reporter_display_name
      FROM message_reports r
      JOIN messages m ON m.id = r.message_id
      JOIN conversations c ON c.id = r.conversation_id
      WHERE ($1 = 'ALL' OR r.status = $1)
      ORDER BY CASE WHEN r.status = 'OPEN' THEN 0 ELSE 1 END, r.created_at DESC
      LIMIT $2`, [statusFilter, limit]);

    // Do NOT return unmasked original_body or downloadUrl in bulk list query.
    // Strip any downloadUrl from payload in bulk list to enforce audit-on-read.
    const reports = result.rows.map(row => {
      let payload = row.message_payload;
      if (row.message_kind === 'ATTACHMENT' && payload && typeof payload === 'object') {
        const { downloadUrl, ...sanitizedPayload } = payload;
        payload = sanitizedPayload;
      }
      return {
        ...row,
        message_payload: payload,
      };
    });

    await database.query(`INSERT INTO chat_audit_logs
      (id, actor_id, actor_role, action, target_type, target_id, metadata, correlation_id)
      VALUES ($1, $2, 'ADMIN', 'ADMIN_LIST_REPORTS', 'REPORT_LIST', 'all', $3, $4)`,
    [randomUUID(), actor, JSON.stringify({ statusFilter, count: reports.length }), req.correlationId]);

    res.json({ reports });
  }));

  router.post('/admin/reports/:reportId/inspect', asyncRoute(async (req, res) => {
    const actor = userId(req);
    requireAdmin(req, fail);
    const reportId = req.params.reportId;
    if (!uuidPattern.test(reportId || '')) {
      throw fail(400, 'INVALID_REQUEST', 'Invalid report id');
    }
    const result = await database.query(`
      SELECT
        r.id,
        r.conversation_id,
        r.message_id,
        r.status,
        m.original_body,
        m.body,
        m.kind AS message_kind,
        m.payload AS message_payload,
        m.moderation_status
      FROM message_reports r
      JOIN messages m ON m.id = r.message_id
      WHERE r.id = $1
    `, [reportId]);
    if (!result.rowCount) {
      throw fail(404, 'REPORT_NOT_FOUND', 'Report not found');
    }
    const report = result.rows[0];

    await database.query(`INSERT INTO chat_audit_logs
      (id, actor_id, actor_role, action, target_type, target_id, metadata, correlation_id)
      VALUES ($1, $2, 'ADMIN', 'ADMIN_READ_ORIGINAL_CONTENT', 'REPORT', $3, $4, $5)`,
    [
      randomUUID(),
      actor,
      reportId,
      JSON.stringify({
        messageId: report.message_id,
        conversationId: report.conversation_id,
        hasOriginalBody: Boolean(report.original_body),
        messageKind: report.message_kind,
      }),
      req.correlationId,
    ]);

    let downloadUrl = null;
    let expiresInSeconds = null;
    if (report.message_kind === 'ATTACHMENT' && report.message_payload?.objectKey) {
      const presigned = await getStorageAdapter().createPresignedGetUrl({
        objectKey: report.message_payload.objectKey,
        fileName: report.message_payload.fileName,
        mimeType: report.message_payload.mimeType,
      });
      downloadUrl = presigned.downloadUrl;
      expiresInSeconds = presigned.expiresInSeconds;
    }

    res.json({
      reportId,
      messageId: report.message_id,
      originalBody: report.original_body,
      body: report.body,
      downloadUrl,
      expiresInSeconds,
    });
  }));

  router.patch('/admin/reports/:reportId', asyncRoute(async (req, res) => {
    const actor = userId(req);
    requireAdmin(req, fail);
    const reportId = req.params.reportId;
    if (!uuidPattern.test(reportId || '')) {
      throw fail(400, 'INVALID_REQUEST', 'Invalid report id');
    }
    const { status, note } = req.body || {};
    if (!['RESOLVED', 'DISMISSED'].includes(status)) {
      throw fail(400, 'INVALID_REQUEST', 'Status must be RESOLVED or DISMISSED');
    }
    const client = await database.connect();
    let updated;
    try {
      await client.query('BEGIN');
      const result = await client.query(`UPDATE message_reports
        SET status = $2, resolved_by = $3, resolved_at = NOW()
        WHERE id = $1
        RETURNING id, conversation_id, message_id, reporter_id, source, reason, status, resolved_by, resolved_at, resolved_by AS reviewed_by, resolved_at AS reviewed_at, created_at`,
      [reportId, status, actor]);
      if (!result.rowCount) {
        throw fail(404, 'REPORT_NOT_FOUND', 'Moderation report not found');
      }
      updated = result.rows[0];
      if (status === 'DISMISSED') {
        const remainingOpen = await client.query(`SELECT 1 FROM message_reports
          WHERE message_id = $1 AND status = 'OPEN' LIMIT 1`, [updated.message_id]);
        if (!remainingOpen.rowCount) {
          await client.query('UPDATE messages SET is_flagged = false WHERE id = $1', [updated.message_id]);
        }
      }
      await client.query(`INSERT INTO chat_audit_logs
        (id, actor_id, actor_role, action, target_type, target_id, metadata, correlation_id)
        VALUES ($1, $2, 'ADMIN', $3, 'REPORT', $4, $5, $6)`,
      [
        randomUUID(),
        actor,
        status === 'RESOLVED' ? 'REPORT_RESOLVED' : 'REPORT_DISMISSED',
        reportId,
        note ? JSON.stringify({ note: String(note).slice(0, 1000) }) : null,
        req.correlationId,
      ]);
      await client.query('COMMIT');
    } catch (error) {
      await client.query('ROLLBACK');
      throw error;
    } finally {
      client.release();
    }

    res.json({ report: updated });
  }));
}

module.exports = {
  enrichAttachmentMessage,
  registerAttachmentAndModerationRoutes,
};

