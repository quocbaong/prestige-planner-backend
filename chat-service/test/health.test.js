const assert = require('node:assert/strict');
const http = require('node:http');
const test = require('node:test');

const app = require('../src/app');

function request(server, path, headers = {}) {
  return new Promise((resolve, reject) => {
    const address = server.address();
    const req = http.get({
      hostname: '127.0.0.1',
      port: address.port,
      path,
      headers
    }, res => {
      let body = '';
      res.setEncoding('utf8');
      res.on('data', chunk => { body += chunk; });
      res.on('end', () => resolve({ statusCode: res.statusCode, headers: res.headers, body }));
    });
    req.on('error', reject);
  });
}

test('liveness and readiness return a stable UP response', async t => {
  const server = http.createServer(app);
  await new Promise(resolve => server.listen(0, resolve));
  t.after(() => server.close());

  for (const path of ['/actuator/health/liveness', '/actuator/health/readiness']) {
    const response = await request(server, path);
    assert.equal(response.statusCode, 200);
    assert.deepEqual(JSON.parse(response.body), { status: 'UP' });
  }
});

test('operational requests propagate a correlation id without credentials', async t => {
  const server = http.createServer(app);
  await new Promise(resolve => server.listen(0, resolve));
  t.after(() => server.close());

  const response = await request(server, '/actuator/prometheus', { 'X-Correlation-Id': 'phase9-test' });
  assert.equal(response.statusCode, 200);
  assert.equal(response.headers['x-correlation-id'], 'phase9-test');
  assert.match(response.body, /chat_service_up 1/);
});
