const express = require('express');
const { requireServiceJwt } = require('../middleware/serviceAuth');

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const isoDate = /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?(?:Z|[+-]\d\d:\d\d)$/;
const events = ['ticket:checked-in', 'event:attendee-checked-in'];

function hasFields(value, keys) {
  return value !== null && typeof value === 'object' && Object.getPrototypeOf(value) === Object.prototype &&
    Object.keys(value).length === keys.length && keys.every(key => Object.hasOwn(value, key));
}

function isIsoDate(value) {
  if (typeof value !== 'string' || !isoDate.test(value) || !Number.isFinite(Date.parse(value))) return false;
  const [year, month, day] = value.slice(0, 10).split('-').map(Number);
  const calendarDate = new Date(0);
  calendarDate.setUTCFullYear(year, month - 1, day);
  return calendarDate.getUTCFullYear() === year && calendarDate.getUTCMonth() === month - 1 && calendarDate.getUTCDate() === day;
}

function createRealtimePublishRouter({ emitToUser }) {
  const router = express.Router();
  router.post('/realtime/users/:userId/events',
    requireServiceJwt({ audience: 'chat-service', allowedSubjects: ['ticket-service'] }), (req, res) => {
      if (typeof req.auth.scope !== 'string' || !req.auth.scope.split(' ').includes('chat:realtime:publish')) {
        return res.status(403).json({ code: 'FORBIDDEN', message: 'Service access denied', correlationId: req.correlationId, details: [] });
      }
      const body = req.body;
      const valid = uuid.test(req.params.userId) && hasFields(body, ['event', 'payload']) &&
        events.includes(body.event) && hasFields(body.payload, ['ticketId', 'eventId', 'checkedInAt']) &&
        typeof body.payload.ticketId === 'string' && uuid.test(body.payload.ticketId) &&
        typeof body.payload.eventId === 'string' && uuid.test(body.payload.eventId) &&
        isIsoDate(body.payload.checkedInAt);
      if (!valid) return res.status(422).json({ code: 'INVALID_REQUEST', message: 'Invalid realtime event', correlationId: req.correlationId, details: [] });
      emitToUser(req.params.userId, body.event, body.payload);
      return res.status(202).json({ accepted: true });
    });
  return router;
}

module.exports = { createRealtimePublishRouter };
