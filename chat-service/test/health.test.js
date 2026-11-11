const assert = require('node:assert/strict');
const http = require('node:http');
const test = require('node:test');

let ready = true;
const dependencyPath = require.resolve('../src/config/dependencies');
require.cache[dependencyPath] = {
  id: dependencyPath, filename: dependencyPath, loaded: true,
  exports: { readiness: async () => ({
    status: ready ? 'UP' : 'DOWN',
    components: { database: { status: ready ? 'UP' : 'DOWN' }, redis: { status: 'UP' } }
  }) }
};
const app = require('../src/app');

function request(server, path, headers = {}, method = 'GET', body) {
  return new Promise((resolve, reject) => {
    const req = http.request({ hostname: '127.0.0.1', port: server.address().port, path, headers, method }, res => {
      let responseBody = '';
      res.setEncoding('utf8');
      res.on('data', chunk => { responseBody += chunk; });
      res.on('end', () => resolve({ statusCode: res.statusCode, headers: res.headers, body: responseBody }));
    });
    req.on('error', reject);
    if (body) req.write(body);
    req.end();
  });
}

test('liveness stays up and readiness reflects dependencies', async t => {
  const server = http.createServer(app);
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => server.close());
  assert.equal((await request(server, '/actuator/health/liveness')).statusCode, 200);
  ready = true;
  let response = await request(server, '/actuator/health/readiness');
  assert.equal(response.statusCode, 200);
  assert.equal(JSON.parse(response.body).components.database.status, 'UP');
  ready = false;
  response = await request(server, '/actuator/health/readiness');
  assert.equal(response.statusCode, 503);
  assert.equal(JSON.parse(response.body).components.database.status, 'DOWN');
});

test('chat health endpoints reject requests without bearer token', async t => {
  const server = http.createServer(app);
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => server.close());
  for (const path of ['/api/v1/chat/health', '/api/v1/chat/ready']) {
    const response = await request(server, path, { 'X-Correlation-Id': 'chat-test' });
    assert.equal(response.statusCode, 401);
    assert.equal(JSON.parse(response.body).correlationId, 'chat-test');
  }
});

test('invalid JSON has a consistent error and correlation id', async t => {
  const server = http.createServer(app);
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => server.close());
  const response = await request(server, '/api/v1/chat/health', {
    'X-Correlation-Id': 'invalid-json', 'Content-Type': 'application/json'
  }, 'POST', '{');
  assert.equal(response.statusCode, 400);
  assert.deepEqual(JSON.parse(response.body), {
    code: 'INVALID_REQUEST', message: 'Invalid request body', correlationId: 'invalid-json', details: []
  });
});

test('operational requests propagate a correlation id', async t => {
  const server = http.createServer(app);
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => server.close());
  const response = await request(server, '/actuator/prometheus', { 'X-Correlation-Id': 'chat-test' });
  assert.equal(response.statusCode, 200);
  assert.equal(response.headers['x-correlation-id'], 'chat-test');
  assert.match(response.body, /chat_service_up 1/);
});
