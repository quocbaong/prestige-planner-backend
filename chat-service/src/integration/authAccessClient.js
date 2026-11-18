const { authInternalUrl, authAccessAudience, authAccessScope } = require('../config/environment');
const { getServiceToken } = require('./serviceTokenClient');

async function accountAccessResult(userId) {
  const controller = new AbortController();
  let timer;
  try {
    return await Promise.race([
      (async () => {
        const token = await getServiceToken(authAccessAudience, authAccessScope);
        if (controller.signal.aborted) return false;
        const response = await fetch(new URL('/api/v1/internal/account-access-checks', authInternalUrl), {
          method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
          body: JSON.stringify({ userId }), signal: controller.signal
        });
        if (response.status !== 200) return false;
        const body = await response.json();
        return body.allowed === true && body.reason === null ? body : false;
      })(),
      new Promise(resolve => { timer = setTimeout(() => { controller.abort(); resolve(false); }, 2000); })
    ]);
  } catch {
    return false;
  } finally {
    clearTimeout(timer);
  }
}
async function checkAccountAccess(userId) {
  return Boolean(await accountAccessResult(userId));
}
module.exports = { checkAccountAccess, accountAccessResult };
