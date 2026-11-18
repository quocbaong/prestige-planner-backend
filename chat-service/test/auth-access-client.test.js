const assert = require('node:assert/strict');
const test = require('node:test');
const config = require('../src/config/environment');
config.authInternalUrl = 'http://localhost:8081';
const tokenClient = require('../src/integration/serviceTokenClient');
const originalToken = tokenClient.getServiceToken;
tokenClient.getServiceToken = async (audience, scope) => {
  assert.equal(audience, 'auth-service');
  assert.equal(scope, 'auth:account-check');
  return 'test-token';
};
const { checkAccountAccess } = require('../src/integration/authAccessClient');

test('access client allows only a verified affirmative response and fails closed', async () => {
  const originalFetch = global.fetch;
  try {
    global.fetch = async (url, options) => {
      assert.equal(url.pathname, '/api/v1/internal/account-access-checks');
      assert.equal(options.headers.Authorization, 'Bearer test-token');
      assert.deepEqual(JSON.parse(options.body), { userId: 'user' });
      return { status: 200, json: async () => ({ allowed: true, reason: null }) };
    };
    assert.equal(await checkAccountAccess('user'), true);
    global.fetch = async () => ({ status: 200, json: async () => ({ allowed: false, reason: 'NO_ACTIVE_SESSION' }) });
    assert.equal(await checkAccountAccess('user'), false);
    global.fetch = async () => ({ status: 503 });
    assert.equal(await checkAccountAccess('user'), false);
    global.fetch = async () => { throw new Error('network'); };
    assert.equal(await checkAccountAccess('user'), false);
    global.fetch = async () => new Promise(() => {});
    assert.equal(await checkAccountAccess('user'), false);
  } finally { global.fetch = originalFetch; tokenClient.getServiceToken = originalToken; }
});
