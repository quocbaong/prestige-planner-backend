const { database } = require('../config/dependencies');
const { emitConversationUpdated } = require('../realtime/realtime');
const { log } = require('../observability/logger');
const { getStorageAdapter, toStagingObjectKey } = require('../storage/s3Storage');

let timer;
let task;
let stopped = true;

async function fetchJson(url, token) {
  if (!token) throw new Error('Missing lifecycle service token');
  const response = await fetch(url, { headers: { 'X-Service-Token': token }, signal: AbortSignal.timeout(3000) });
  if (response.status === 404) return null;
  if (!response.ok) throw new Error(`Lifecycle dependency returned ${response.status}`);
  return response.json();
}

async function sweepDatedLifecycle() {
  const candidates = await database.query(`SELECT id,context_type,context_id,event_id,organizer_id,updated_at::text AS updated_at
    FROM conversations WHERE type='HUMAN_CHAT' AND context_type IN ('BOOKING','EVENT') AND stage <> 'ARCHIVED' AND NOT is_disputed
    ORDER BY updated_at,id`);
  for (const row of candidates.rows) {
    try {
      let eventId = row.context_type === 'EVENT' ? row.context_id : row.event_id;
      let cutoff = null;
      if (row.context_type === 'BOOKING') {
        const url = new URL('/api/v1/internal/marketplace/context-verify', process.env.MARKETPLACE_INTERNAL_URL || 'http://localhost:8087');
        for (const [key, value] of Object.entries({ contextType: 'BOOKING', contextId: row.context_id,
          requesterId: row.organizer_id, requesterRole: 'ORGANIZER' })) url.searchParams.set(key, value);
        const booking = await fetchJson(url, process.env.CHAT_MARKETPLACE_INTERNAL_TOKEN);
        if (booking && (booking.organizerId !== row.organizer_id || typeof booking.bookingStatus !== 'string')) throw new Error('Invalid booking lifecycle response');
        eventId = booking?.eventId || null;
        if (booking?.bookingStatus === 'CANCELLED') {
          const time = Date.parse(booking.cancelledAt);
          if (Number.isFinite(time)) cutoff = new Date(time + 14 * 86400000);
          eventId = null;
        }
      }
      if (!cutoff && typeof eventId === 'string' && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(eventId)) {
        const url = new URL(`/api/v1/internal/events/${encodeURIComponent(eventId)}/ownership`, process.env.EVENT_SERVICE_URL || 'http://localhost:8083');
        const event = await fetchJson(url, process.env.EVENT_COMPATIBILITY_TOKEN);
        if (event && String(event.eventId).toLowerCase() !== eventId.toLowerCase()) throw new Error('Invalid event lifecycle response');
        const time = Date.parse(event?.endDate);
        if (Number.isFinite(time)) cutoff = new Date(time + (row.context_type === 'EVENT' ? 7 : 14) * 86400000);
      }
      const changed = await database.query(`UPDATE conversations SET archive_after_at=$3,archive_pending_manual_review=($3::timestamptz IS NULL),
        stage=CASE WHEN $3::timestamptz <= CURRENT_TIMESTAMP THEN 'ARCHIVED' ELSE stage END,
        archived_at=CASE WHEN $3::timestamptz <= CURRENT_TIMESTAMP THEN CURRENT_TIMESTAMP ELSE archived_at END,
        updated_at=CURRENT_TIMESTAMP WHERE id=$1 AND type='HUMAN_CHAT' AND updated_at=$2::timestamptz AND stage <> 'ARCHIVED' AND NOT is_disputed
          AND (archive_after_at IS DISTINCT FROM $3::timestamptz
            OR archive_pending_manual_review IS DISTINCT FROM ($3::timestamptz IS NULL)
            OR ($3::timestamptz IS NOT NULL AND $3::timestamptz <= CURRENT_TIMESTAMP))
        RETURNING id,stage`, [row.id, row.updated_at, cutoff]);
      if (changed.rowCount && changed.rows[0].stage === 'ARCHIVED') await emitConversationUpdated(row.id);
    } catch (error) { log('error', 'lifecycle.context.failed', { conversationId: row.id, error: error.message }); }
  }
}

async function sweepInquiryLifecycle() {
  const closed = await database.query(`UPDATE conversations SET previous_stage=stage,stage='CLOSED',
    closed_at=CURRENT_TIMESTAMP,updated_at=CURRENT_TIMESTAMP
    WHERE type='HUMAN_CHAT' AND context_type IN ('SERVICE','RFP') AND stage IN ('INQUIRY','NEGOTIATION') AND NOT is_disputed
      AND last_message_at < CURRENT_TIMESTAMP - INTERVAL '14 days' RETURNING id`);
  const archived = await database.query(`UPDATE conversations SET stage='ARCHIVED',archived_at=CURRENT_TIMESTAMP,
    updated_at=CURRENT_TIMESTAMP WHERE type='HUMAN_CHAT' AND context_type IN ('SERVICE','RFP') AND stage='CLOSED' AND NOT is_disputed
      AND closed_at < CURRENT_TIMESTAMP - INTERVAL '30 days' RETURNING id`);
  for (const row of [...closed.rows, ...archived.rows]) {
    await emitConversationUpdated(row.id).catch(error => log('error', 'lifecycle.emit.failed', { error: error.message }));
  }
  return { closed: closed.rowCount, archived: archived.rowCount };
}

async function sweepPendingAttachments() {
  const stale = await database.query(`SELECT id FROM message_attachments
    WHERE storage_cleaned_at IS NULL AND (
      status = 'DELETED' OR (status IN ('PENDING', 'ATTACHED')
        AND created_at < CURRENT_TIMESTAMP - INTERVAL '24 hours'))
    ORDER BY created_at ASC LIMIT 100`);
  const storage = getStorageAdapter();
  let deleted = 0;
  for (const row of stale.rows) {
    try {
      const claimed = await database.query(
        `UPDATE message_attachments SET status = CASE WHEN status = 'PENDING' THEN 'DELETED' ELSE status END
         WHERE id = $1 AND storage_cleaned_at IS NULL AND (status = 'DELETED' OR
           (status IN ('PENDING', 'ATTACHED') AND created_at < CURRENT_TIMESTAMP - INTERVAL '24 hours'))
         RETURNING object_key, status`,
        [row.id]
      );
      if (!claimed.rowCount) {
        continue;
      }
      const stagingKey = toStagingObjectKey(claimed.rows[0].object_key);
      await storage.deleteObject(stagingKey);
      if (claimed.rows[0].status === 'DELETED') await storage.deleteObject(claimed.rows[0].object_key);
      await database.query('UPDATE message_attachments SET storage_cleaned_at = NOW() WHERE id = $1 AND status = $2',
        [row.id, claimed.rows[0].status]);
      deleted++;
    } catch (error) {
      log('error', 'lifecycle.attachment_sweep.failed', { attachmentId: row.id, error: error.message });
    }
  }
  return { deleted };
}

function schedule() {
  if (stopped) return;
  task = (async () => { await sweepInquiryLifecycle(); await sweepDatedLifecycle(); await sweepPendingAttachments(); })()
    .catch(error => log('error', 'lifecycle.sweep.failed', { error: error.message }))
    .finally(() => { if (!stopped) timer = setTimeout(schedule, 15 * 60 * 1000); });
}
function startLifecycleWorker() { stopped = false; schedule(); }
async function stopLifecycleWorker() { stopped = true; clearTimeout(timer); if (task) await task; }
module.exports = { sweepInquiryLifecycle, sweepDatedLifecycle, sweepPendingAttachments, startLifecycleWorker, stopLifecycleWorker };
