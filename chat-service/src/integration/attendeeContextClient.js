const { fail } = require('../routes/conversationRoutes');

async function requestJson(baseUrl, path, token, service) {
  if (!token) throw fail(503, `${service}_UNAVAILABLE`, `${service} verification is unavailable`);
  let response;
  try {
    response = await fetch(new URL(path, baseUrl), {
      headers: { 'X-Service-Token': token }, signal: AbortSignal.timeout(3000)
    });
  } catch (_) { throw fail(503, `${service}_UNAVAILABLE`, `${service} verification is unavailable`); }
  if (response.status === 404 && service === 'EVENT') throw fail(404, 'EVENT_NOT_FOUND', 'Event not found');
  if (!response.ok) throw fail(503, `${service}_UNAVAILABLE`, `${service} verification is unavailable`);
  try { return await response.json(); }
  catch (_) { throw fail(503, `${service}_UNAVAILABLE`, `${service} verification is unavailable`); }
}

async function verifyEvent(eventId, { allowUnavailable = false } = {}) {
  const event = await requestJson(process.env.EVENT_SERVICE_URL || 'http://localhost:8083',
    `/api/v1/internal/events/${encodeURIComponent(eventId)}/ownership`, process.env.EVENT_COMPATIBILITY_TOKEN, 'EVENT');
  if (event.eventId !== eventId || typeof event.organizerId !== 'string' || !event.organizerId ||
      typeof event.isApproved !== 'boolean' || typeof event.status !== 'string') {
    throw fail(503, 'EVENT_UNAVAILABLE', 'EVENT verification is unavailable');
  }
  if (!allowUnavailable && (!event.isApproved || event.status !== 'PUBLISHED')) throw fail(403, 'EVENT_UNAVAILABLE_FOR_CHAT', 'Event is not available for chat');
  return event;
}

async function getAttendeeStatus(eventId, userId) {
  const result = await requestJson(process.env.ORDER_SERVICE_URL || 'http://localhost:8085',
    `/api/v1/internal/orders/events/${encodeURIComponent(eventId)}/attendees/${encodeURIComponent(userId)}/status`,
    process.env.TICKET_COMPATIBILITY_TOKEN, 'ORDER');
  if (typeof result.hasConfirmedTicket !== 'boolean' ||
      (result.registrationCode !== null && typeof result.registrationCode !== 'string')) {
    throw fail(503, 'ORDER_UNAVAILABLE', 'ORDER verification is unavailable');
  }
  return result;
}

module.exports = { verifyEvent, getAttendeeStatus };
