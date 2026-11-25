const { authInternalUrl } = require('../config/environment');
const { getServiceToken } = require('./serviceTokenClient');
const { log } = require('../observability/logger');
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const validDate = value => typeof value === 'string' && Number.isFinite(Date.parse(value));
function createAuthAuthorizationClient({ baseUrl = authInternalUrl, token = getServiceToken, fetchImpl = fetch, timeoutMs = 2000 } = {}) {
  async function request(path, scope, body, headers = {}) {
    const controller = new AbortController(); let timer;
    try {
      const timeout = new Promise((_, reject) => { timer = setTimeout(() => { controller.abort(); reject(new Error('timeout')); }, timeoutMs); });
      return await Promise.race([(async () => {
        const jwt = await token('auth-service', scope);
        if (controller.signal.aborted) throw new Error('timeout');
        const response = await fetchImpl(new URL(path, baseUrl), { method: 'POST', headers: { Authorization: `Bearer ${jwt}`, 'Content-Type': 'application/json', ...headers }, body: JSON.stringify(body), signal: controller.signal });
        if (!response.ok) throw new Error('unavailable');
        return await response.json();
      })(), timeout]);
    } catch { throw new Error('AI authorization request failed'); }
    finally { clearTimeout(timer); controller.abort(); }
  }
  return {
    async register({ userToken, runId, deadlineAt }) {
      if (typeof userToken !== 'string' || !userToken) throw new Error('AI authorization request failed');
      const result = await request('/api/v1/internal/ai-authorizations', 'auth:ai-authorization:register', { runId, feature: 'AI_CHAT', resourceConstraints: [], deadlineAt }, { 'X-User-Token': userToken });
      if (!uuid.test(result?.authorizationRef || '') || !validDate(result.expiresAt) || Date.parse(result.expiresAt) <= Date.now() || !Array.isArray(result.allowedScopes) || !result.allowedScopes.every(x => typeof x === 'string' && x)) throw new Error('AI authorization request failed');
      return result;
    },
    async revoke(ref, key, reason) {
      if (!uuid.test(ref || '')) throw new Error('AI authorization request failed');
      return request(`/api/v1/internal/ai-authorizations/${ref}/revoke`, 'auth:ai-authorization:revoke', { reason }, { 'Idempotency-Key': key });
    },
    async introspect(ref) {
      if (!uuid.test(ref || '')) throw new Error('AI authorization request failed');
      const result = await request('/api/v1/internal/ai-authorizations/introspect', 'auth:ai-authorization:introspect', { authorizationRef: ref });
      if (typeof result?.active !== 'boolean' || (result.active && (!uuid.test(result.subjectRef || '') || !Number.isSafeInteger(result.accessVersion) || !validDate(result.expiresAt)))) throw new Error('AI authorization request failed');
      return { active: result.active, subjectRef: result.subjectRef, accessVersion: result.accessVersion, expiresAt: result.expiresAt };
    }
  };
}
const client = createAuthAuthorizationClient();
async function revokeRun(ref, runId, clientOverride = client) {
  if (!ref) return;
  try { await clientOverride.revoke(ref, `revoke:${runId}`, 'RUN_TERMINAL'); }
  catch { log('warn', 'ai.authorization.revoke_failed', { runId }); }
}
module.exports = { ...client, createAuthAuthorizationClient, revokeRun };
