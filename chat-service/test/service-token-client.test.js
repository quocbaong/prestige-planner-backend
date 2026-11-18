const assert = require('node:assert/strict');
const http = require('node:http');
const test = require('node:test');

test('client caches credentials safely and refreshes before expiry', async t => {
  const requests = [];
  const server = http.createServer((req, res) => {
    let body = '';
    req.on('data', chunk => { body += chunk; });
    req.on('end', () => {
      requests.push({ path: req.url, method: req.method, body: JSON.parse(body) });
      res.setHeader('Content-Type', 'application/json');
      res.end(JSON.stringify({ access_token: `test-token-${requests.length}`, token_type: 'Bearer', expires_in: 60 }));
    });
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => server.close());
  process.env.AUTH_INTERNAL_URL = `http://127.0.0.1:${server.address().port}`;
  process.env.SERVICE_CLIENT_SECRET_CHAT_SERVICE = 'test-secret';
  const logs = [];
  const originalLog = console.log;
  const originalError = console.error;
  console.log = console.error = (...args) => logs.push(args.join(' '));
  t.after(() => { console.log = originalLog; console.error = originalError; });
  const { getServiceToken } = require('../src/integration/serviceTokenClient');
  const now = Date.now;
  let time = now();
  Date.now = () => time;
  t.after(() => { Date.now = now; });
  assert.equal(await getServiceToken(), 'test-token-1');
  assert.equal(await getServiceToken(), 'test-token-1');
  assert.equal(requests.length, 1);
  assert.deepEqual(requests[0], { path: '/api/v1/internal/service-tokens', method: 'POST', body: {
    grant_type: 'client_credentials', client_id: 'chat-service', client_secret: 'test-secret', audience: 'ai-service'
  } });
  time += 31000;
  assert.equal(await getServiceToken(), 'test-token-2');
  assert.equal(requests.length, 2);
  assert.equal(logs.join(' ').includes('test-token'), false);
  assert.equal(logs.join(' ').includes('test-secret'), false);
});

test('empty secret fails before any network call', async () => {
  const config = require('../src/config/environment');
  const clientPath = require.resolve('../src/integration/serviceTokenClient');
  config.serviceClientSecretChatService = '   ';
  delete require.cache[clientPath];
  const originalFetch = global.fetch;
  let calls = 0;
  global.fetch = async () => { calls++; throw new Error('unexpected network call'); };
  try {
    await assert.rejects(require(clientPath).getServiceToken(), /not configured/);
    assert.equal(calls, 0);
  } finally { global.fetch = originalFetch; }
});

test('tokens are cached separately by audience and scope', async () => {
  const config = require('../src/config/environment');
  config.serviceClientSecretChatService = 'test-secret';
  const path = require.resolve('../src/integration/serviceTokenClient');
  delete require.cache[path];
  const originalFetch = global.fetch;
  const requests = [];
  global.fetch = async (url, options) => {
    requests.push(JSON.parse(options.body));
    return { ok: true, json: async () => ({ access_token: `token-${requests.length}`, token_type: 'Bearer', expires_in: 60 }) };
  };
  try {
    const { getServiceToken } = require(path);
    assert.equal(await getServiceToken(), 'token-1');
    assert.equal(await getServiceToken('auth-service', 'auth:account-check'), 'token-2');
    assert.equal(await getServiceToken('auth-service', 'auth:account-check'), 'token-2');
    assert.equal(await getServiceToken('auth-service'), 'token-3');
    assert.equal(await getServiceToken(), 'token-1');
    assert.equal(requests[1].scope, 'auth:account-check');
    assert.equal(requests[1].audience, 'auth-service');
    assert.equal(requests.length, 3);
  } finally { global.fetch = originalFetch; }
});
