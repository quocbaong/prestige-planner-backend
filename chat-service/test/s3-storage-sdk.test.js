const assert = require('node:assert/strict');
const http = require('node:http');
const test = require('node:test');
const { getStorageAdapter, resetStorageAdapter } = require('../src/storage/s3Storage');

test('SDK storage preserves staging for recovery and reuses a matching final object', async t => {
  const objects = new Map([['staging/chat/c/a', { body: 'file', type: 'application/pdf', etag: '"etag-a"' }]]);
  let copies = 0;
  const server = http.createServer((req, res) => {
    const key = decodeURIComponent(new URL(req.url, 'http://localhost').pathname).replace(/^\/bucket\/?/, '');
    if (req.method === 'HEAD' && !key) return res.writeHead(200).end();
    if (req.method === 'HEAD') {
      const object = objects.get(key);
      if (!object) return res.writeHead(404).end();
      return res.writeHead(200, { 'Content-Length': Buffer.byteLength(object.body), 'Content-Type': object.type, ETag: object.etag }).end();
    }
    if (req.method === 'PUT' && req.headers['x-amz-copy-source']) {
      const source = decodeURIComponent(req.headers['x-amz-copy-source']).replace(/^\/bucket\//, '');
      const object = objects.get(source);
      if (!object || req.headers['x-amz-copy-source-if-match'] !== object.etag) return res.writeHead(412).end();
      copies += 1;
      objects.set(key, { ...object });
      return res.writeHead(200, { 'Content-Type': 'application/xml' }).end('<CopyObjectResult><ETag>"etag-a"</ETag></CopyObjectResult>');
    }
    if (req.method === 'DELETE') { objects.delete(key); return res.writeHead(204).end(); }
    return res.writeHead(405).end();
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => { server.close(); resetStorageAdapter(); });
  const endpoint = `http://127.0.0.1:${server.address().port}`;
  const config = { endpoint, publicEndpoint: endpoint, region: 'us-east-1', forcePathStyle: true,
    bucketName: 'bucket', accessKey: 'access', secretKey: 'secret' };
  resetStorageAdapter();
  const storage = getStorageAdapter();
  await storage.ensureBucketExists(config);
  const options = { config, expectedEtag: '"etag-a"', expectedSize: 4, expectedMime: 'application/pdf' };
  await storage.promoteStagingObject('chat/c/a', options);
  assert.equal(objects.get('chat/c/a').body, 'file');
  assert.equal(objects.has('staging/chat/c/a'), true);
  await storage.promoteStagingObject('chat/c/a', options);
  assert.equal(copies, 1);
  await assert.rejects(storage.promoteStagingObject('chat/c/a', { ...options, expectedEtag: '"changed"' }));
  assert.equal(objects.get('chat/c/a').body, 'file');
});
