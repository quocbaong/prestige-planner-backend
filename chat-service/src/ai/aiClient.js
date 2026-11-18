const { aiInternalUrl } = require('../config/environment');
const { getServiceToken } = require('../integration/serviceTokenClient');
function createAiClient({ baseUrl = aiInternalUrl, token = getServiceToken, fetchImpl = fetch, timeoutMs = 1800 } = {}) {
  return { async checkQuota(requesterRef) {
    const controller = new AbortController();
    let timer;
    try {
      const timeout = new Promise((_, reject) => { timer = setTimeout(() => { controller.abort(); reject(new Error('timeout')); }, timeoutMs); });
      return await Promise.race([(async () => {
        const jwt = await token('ai-service');
        if (controller.signal.aborted) throw new Error('timeout');
        const response = await fetchImpl(new URL('/internal/v1/quota-checks', baseUrl), { method: 'POST', headers: { Authorization: `Bearer ${jwt}`, 'Content-Type': 'application/json' }, body: JSON.stringify({ requesterRef }), signal: controller.signal });
        if (!response.ok) throw new Error('unavailable');
        const result = await response.json();
        if (result.allowed === true) return result;
        if (result.allowed !== false || !['AI_QUOTA_EXCEEDED', 'AI_CONCURRENCY_LIMIT'].includes(result.code) || typeof result.reason !== 'string' || !result.reason || !Number.isSafeInteger(result.retryAfterSeconds) || result.retryAfterSeconds < 0) throw new Error('invalid');
        return result;
      })(), timeout]);
    } finally { clearTimeout(timer); controller.abort(); }
  } };
}
module.exports = { createAiClient, checkQuota: createAiClient().checkQuota };
