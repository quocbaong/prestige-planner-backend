const { authInternalUrl, serviceClientSecretChatService } = require('../config/environment');

let cachedToken;
let refreshAt = 0;
let pending;

async function getServiceToken() {
  if (!serviceClientSecretChatService.trim()) throw new Error('Service client secret is not configured');
  if (cachedToken && Date.now() < refreshAt) return cachedToken;
  if (pending) return pending;
  pending = (async () => {
    try {
      const startedAt = Date.now();
      const response = await fetch(new URL('/api/v1/internal/service-tokens', authInternalUrl), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ grant_type: 'client_credentials', client_id: 'chat-service',
          client_secret: serviceClientSecretChatService, audience: 'ai-service' }),
        signal: AbortSignal.timeout(5000)
      });
      if (!response.ok) throw new Error();
      const body = await response.json();
      if (typeof body.access_token !== 'string' || !body.access_token.trim() ||
          body.token_type !== 'Bearer' || !Number.isFinite(body.expires_in) || body.expires_in <= 0) throw new Error();
      cachedToken = body.access_token;
      refreshAt = startedAt + Math.max(0, body.expires_in * 1000 - 30000);
      return cachedToken;
    } catch {
      throw new Error('Service token request failed');
    }
  })();
  try { return await pending; } finally { pending = undefined; }
}

module.exports = { getServiceToken };
