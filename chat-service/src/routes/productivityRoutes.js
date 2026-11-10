const { randomUUID } = require('node:crypto');
const { database } = require('../config/dependencies');
const {
  DEFAULT_TIMEZONE,
  DEFAULT_QUICK_REPLIES_BY_ROLE,
  DEFAULT_AUTO_AWAY_MESSAGE_BY_ROLE,
  requireProductiveRole,
  validateQuickReplyInput,
  validateAutoAwayInput,
  isAutoAwayActive,
} = require('../domain/productivity');

const MAX_QUICK_REPLIES_PER_USER = 50;

function formatAutoAwaySettings(row, actor, role) {
  const base = row || {
    user_id: actor,
    role,
    enabled: false,
    schedule_enabled: false,
    start_time: '22:00',
    end_time: '07:30',
    timezone: DEFAULT_TIMEZONE,
    message_body: DEFAULT_AUTO_AWAY_MESSAGE_BY_ROLE[role] || DEFAULT_AUTO_AWAY_MESSAGE_BY_ROLE.VENDOR,
    updated_at: null,
  };
  return {
    user_id: base.user_id,
    role: base.role,
    enabled: Boolean(base.enabled),
    schedule_enabled: Boolean(base.schedule_enabled),
    start_time: base.start_time,
    end_time: base.end_time,
    timezone: base.timezone || DEFAULT_TIMEZONE,
    message_body: base.message_body,
    updated_at: base.updated_at || null,
    isCurrentlyActive: isAutoAwayActive(base, new Date()),
  };
}

function registerProductivityRoutes(router, { asyncRoute, userId, uuidPattern, fail }) {
  router.get('/quick-replies', asyncRoute(async (req, res) => {
    const actor = userId(req);
    const role = requireProductiveRole(req, fail);
    const result = await database.query(
      `SELECT id, user_id, role, shortcut, title, body, sort_order, created_at, updated_at
       FROM chat_quick_replies
       WHERE user_id = $1
       ORDER BY sort_order ASC, created_at ASC`,
      [actor]
    );
    res.json({
      quickReplies: result.rows,
      suggestedDefaults: DEFAULT_QUICK_REPLIES_BY_ROLE[role] || [],
    });
  }));

  router.post('/quick-replies/seed-defaults', asyncRoute(async (req, res) => {
    const actor = userId(req);
    const role = requireProductiveRole(req, fail);
    const defaults = DEFAULT_QUICK_REPLIES_BY_ROLE[role] || [];
    const client = await database.connect();
    try {
      await client.query('BEGIN');
      for (const item of defaults) {
        await client.query(
          `INSERT INTO chat_quick_replies (id, user_id, role, shortcut, title, body, sort_order)
           VALUES ($1, $2, $3, $4, $5, $6, $7)
           ON CONFLICT (user_id, shortcut) DO NOTHING`,
          [randomUUID(), actor, role, item.shortcut, item.title, item.body, item.sortOrder]
        );
      }
      const listResult = await client.query(
        `SELECT id, user_id, role, shortcut, title, body, sort_order, created_at, updated_at
         FROM chat_quick_replies
         WHERE user_id = $1
         ORDER BY sort_order ASC, created_at ASC`,
        [actor]
      );
      await client.query('COMMIT');
      res.status(201).json({ quickReplies: listResult.rows });
    } catch (error) {
      await client.query('ROLLBACK');
      throw error;
    } finally {
      client.release();
    }
  }));

  router.post('/quick-replies', asyncRoute(async (req, res) => {
    const actor = userId(req);
    const role = requireProductiveRole(req, fail);
    const { shortcut, title, body, sortOrder } = validateQuickReplyInput(req.body, fail);

    const countResult = await database.query(
      'SELECT count(*)::int AS count FROM chat_quick_replies WHERE user_id = $1',
      [actor]
    );
    if ((countResult.rows[0]?.count || 0) >= MAX_QUICK_REPLIES_PER_USER) {
      throw fail(400, 'QUICK_REPLY_LIMIT_REACHED', `Maximum of ${MAX_QUICK_REPLIES_PER_USER} quick replies allowed`);
    }

    try {
      const inserted = await database.query(
        `INSERT INTO chat_quick_replies (id, user_id, role, shortcut, title, body, sort_order)
         VALUES ($1, $2, $3, $4, $5, $6, $7)
         RETURNING id, user_id, role, shortcut, title, body, sort_order, created_at, updated_at`,
        [randomUUID(), actor, role, shortcut, title, body, sortOrder]
      );
      res.status(201).json({ quickReply: inserted.rows[0] });
    } catch (error) {
      if (error.code === '23505') {
        throw fail(409, 'SHORTCUT_ALREADY_EXISTS', `Shortcut /${shortcut} already exists`);
      }
      throw error;
    }
  }));

  router.put('/quick-replies/:replyId', asyncRoute(async (req, res) => {
    const actor = userId(req);
    requireProductiveRole(req, fail);
    const replyId = req.params.replyId;
    if (!uuidPattern.test(replyId || '')) {
      throw fail(400, 'INVALID_REQUEST', 'Invalid quick reply id');
    }
    const { shortcut, title, body, sortOrder } = validateQuickReplyInput(req.body, fail);
    try {
      const updated = await database.query(
        `UPDATE chat_quick_replies
         SET shortcut = $3, title = $4, body = $5, sort_order = $6, updated_at = NOW()
         WHERE id = $1 AND user_id = $2
         RETURNING id, user_id, role, shortcut, title, body, sort_order, created_at, updated_at`,
        [replyId, actor, shortcut, title, body, sortOrder]
      );
      if (!updated.rowCount) {
        throw fail(404, 'QUICK_REPLY_NOT_FOUND', 'Quick reply not found');
      }
      res.json({ quickReply: updated.rows[0] });
    } catch (error) {
      if (error.code === '23505') {
        throw fail(409, 'SHORTCUT_ALREADY_EXISTS', `Shortcut /${shortcut} already exists`);
      }
      throw error;
    }
  }));

  router.delete('/quick-replies/:replyId', asyncRoute(async (req, res) => {
    const actor = userId(req);
    requireProductiveRole(req, fail);
    const replyId = req.params.replyId;
    if (!uuidPattern.test(replyId || '')) {
      throw fail(400, 'INVALID_REQUEST', 'Invalid quick reply id');
    }
    const deleted = await database.query(
      'DELETE FROM chat_quick_replies WHERE id = $1 AND user_id = $2 RETURNING id',
      [replyId, actor]
    );
    if (!deleted.rowCount) {
      throw fail(404, 'QUICK_REPLY_NOT_FOUND', 'Quick reply not found');
    }
    res.json({ deleted: true, id: replyId });
  }));

  router.get('/auto-away', asyncRoute(async (req, res) => {
    const actor = userId(req);
    const role = requireProductiveRole(req, fail);
    const result = await database.query(
      `SELECT user_id, role, enabled, schedule_enabled, start_time, end_time, timezone, message_body, updated_at
       FROM chat_auto_away_settings
       WHERE user_id = $1`,
      [actor]
    );
    res.json({ settings: formatAutoAwaySettings(result.rows[0], actor, role) });
  }));

  router.put('/auto-away', asyncRoute(async (req, res) => {
    const actor = userId(req);
    const role = requireProductiveRole(req, fail);
    const validated = validateAutoAwayInput(req.body, role, fail);

    const upserted = await database.query(
      `INSERT INTO chat_auto_away_settings
        (user_id, role, enabled, schedule_enabled, start_time, end_time, timezone, message_body, updated_at)
       VALUES ($1, $2, $3, $4, $5, $6, $7, $8, NOW())
       ON CONFLICT (user_id) DO UPDATE SET
         role = EXCLUDED.role,
         enabled = EXCLUDED.enabled,
         schedule_enabled = EXCLUDED.schedule_enabled,
         start_time = EXCLUDED.start_time,
         end_time = EXCLUDED.end_time,
         timezone = EXCLUDED.timezone,
         message_body = EXCLUDED.message_body,
         updated_at = NOW()
       RETURNING user_id, role, enabled, schedule_enabled, start_time, end_time, timezone, message_body, updated_at`,
      [
        actor,
        role,
        validated.enabled,
        validated.scheduleEnabled,
        validated.startTime,
        validated.endTime,
        validated.timezone,
        validated.messageBody,
      ]
    );
    res.json({ settings: formatAutoAwaySettings(upserted.rows[0], actor, role) });
  }));
}

module.exports = { registerProductivityRoutes };

