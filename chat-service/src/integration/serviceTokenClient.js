const { authInternalUrl, serviceClientSecretChatService } = require('../config/environment');

const cache = new Map();
async function getServiceToken(audience = 'ai-service', scope) {
  if (!serviceClientSecretChatService.trim()) throw new Error('Service client secret is not configured');
  const key = JSON.stringify([audience, scope || null]);
  let entry = cache.get(key);
  if (entry?.token && Date.now() < entry.refreshAt) return entry.token;
  if (entry?.pending) return entry.pending;
  entry = {};
  cache.set(key, entry);
  entry.pending = (async () => {
    try {
      const startedAt = Date.now();
      const body = { grant_type: 'client_credentials', client_id: 'chat-service',
        client_secret: serviceClientSecretChatService, audience };
      if (scope) body.scope = scope;
      const response = await fetch(new URL('/api/v1/internal/service-tokens', authInternalUrl), {
        method: 'POST', headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(body), signal: AbortSignal.timeout(5000)
      });
      if (!response.ok) throw new Error();
      const result = await response.json();
      if (typeof result.access_token !== 'string' || !result.access_token.trim() ||
          result.token_type !== 'Bearer' || !Number.isFinite(result.expires_in) || result.expires_in <= 0) throw new Error();
      entry.token = result.access_token;
      entry.refreshAt = startedAt + Math.max(0, result.expires_in * 1000 - 30000);
      return entry.token;
    } catch {
      throw new Error('Service token request failed');
    }
  })();
  try { return await entry.pending; } finally { entry.pending = undefined; }
}
module.exports = { getServiceToken };
