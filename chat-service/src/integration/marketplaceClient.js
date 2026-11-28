const { fail } = require('../routes/conversationRoutes');

async function verifyContext({ contextType, contextId, requesterId, requesterRole, counterpartId }) {
  const baseUrl = process.env.MARKETPLACE_INTERNAL_URL || 'http://localhost:8087';
  const serviceToken = process.env.CHAT_MARKETPLACE_INTERNAL_TOKEN;
  if (!serviceToken) throw fail(503, 'MARKETPLACE_UNAVAILABLE', 'Marketplace verification is unavailable');
  const url = new URL('/api/v1/internal/marketplace/context-verify', baseUrl);
  for (const [key, value] of Object.entries({ contextType, contextId, requesterId, requesterRole })) {
    url.searchParams.set(key, value);
  }
  if (counterpartId !== undefined) url.searchParams.set('counterpartId', counterpartId);
  let response;
  try {
    response = await fetch(url, { headers: { 'X-Service-Token': serviceToken }, signal: AbortSignal.timeout(3000) });
  } catch (_) { throw fail(503, 'MARKETPLACE_UNAVAILABLE', 'Marketplace verification is unavailable'); }
  if (response.status === 403 || response.status === 404) throw fail(403, 'FORBIDDEN', 'Not authorized for this context');
  if (!response.ok) throw fail(503, 'MARKETPLACE_UNAVAILABLE', 'Marketplace verification is unavailable');
  try {
    const result = await response.json();
    if (typeof result.organizerId !== 'string' || !result.organizerId || typeof result.vendorId !== 'string' || !result.vendorId ||
        result.organizerId === result.vendorId || ![result.organizerId, result.vendorId].includes(requesterId)) throw new Error();
    return result;
  } catch (_) { throw fail(503, 'MARKETPLACE_UNAVAILABLE', 'Marketplace verification is unavailable'); }
}

module.exports = { verifyContext };
