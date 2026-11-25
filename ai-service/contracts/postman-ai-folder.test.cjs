const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');
const test = require('node:test');
const read = p => JSON.parse(fs.readFileSync(p, 'utf8').replace(/^\uFEFF/, ''));
const collection = read(path.join(__dirname, '../../postman/Prestige-Planner.postman_collection.json'));
const specs = ['ai-chat.openapi.json', 'ai-knowledge.openapi.json'].map(f => read(path.join(__dirname, f)));
const folders = collection.item.filter(item => item.name === 'AI (contract, not implemented)');
const expected = [
  ['GET', '/api/v1/ai/capabilities'], ['POST', '/api/v1/chat/ai/conversations'],
  ['GET', '/api/v1/chat/conversations'], ['GET', '/api/v1/chat/conversations/{id}/messages'], ['POST', '/api/v1/chat/conversations/{id}/handover'],
  ['GET', '/api/v1/chat/conversations/{id}/handovers/{operationId}'], ['POST', '/api/v1/chat/conversations/{id}/messages'],
  ['GET', '/api/v1/chat/conversations/{id}/ai-runs/{runId}'],
  ['POST', '/api/v1/chat/conversations/{id}/ai-runs/{runId}/retry'],
  ['POST', '/api/v1/chat/conversations/{id}/ai-runs/{runId}/cancel'],
  ['POST', '/api/v1/chat/ai/conversations/{id}/archive'],
  ['POST', '/api/v1/ai/feedback'], ['GET', '/api/v1/ai/usage/me'],
  ['POST', '/api/v1/ai/knowledge/documents'], ['GET', '/api/v1/ai/knowledge/documents'],
  ['GET', '/api/v1/ai/citations/{citationId}'],
  ['GET', '/api/v1/ai/knowledge/documents/{id}'],
  ['DELETE', '/api/v1/ai/knowledge/documents/{id}'],
  ['POST', '/api/v1/ai/knowledge/documents/{id}/versions'],
  ['POST', '/api/v1/ai/knowledge/documents/{id}/versions/{n}/submit'],
  ['POST', '/api/v1/ai/knowledge/documents/{id}/versions/{n}/review'],
  ['POST', '/api/v1/ai/knowledge/documents/{id}/versions/{n}/activate'],
  ['POST', '/api/v1/ai/knowledge/documents/{id}/versions/{n}/withdraw'],
  ['POST', '/api/v1/ai/knowledge/documents/{id}/reindex'],
  ['GET', '/api/v1/ai/knowledge/jobs/{id}'],
];
function operation(request) {
  const raw = request.url.raw.split('?')[0].replace(/^\{\{gateway_service_url\}\}/, '');
  for (const spec of specs) for (const [route, methods] of Object.entries(spec.paths)) {
    const full = (spec.servers?.[0]?.url || '') + route;
    const actual = raw.split('/'), template = full.split('/');
    if (actual.length === template.length && template.every((s, i) => /^\{[^{}]+\}$/.test(s) ? /^\{\{[^{}]+\}\}$/.test(actual[i]) : s === actual[i]) && methods[request.method.toLowerCase()]) return {full, spec, op: methods[request.method.toLowerCase()]};
  }
  assert.fail(`No OpenAPI operation for ${request.method} ${raw}`);
}
test('AI folder covers public OpenAPI operations and required idempotency headers', () => {
  assert.equal(folders.length, 1);
  const found = folders[0].item.map(({request}) => {
    const {full, spec, op} = operation(request);
    const params = (op.parameters || []).map(p => p.$ref ? spec.components.parameters[p.$ref.split('/').pop()] : p);
    if (params.some(p => p.name === 'Idempotency-Key' && p.required)) assert.ok(request.header.some(h => h.key === 'Idempotency-Key' && h.value === '{{Idempotency-Key}}'));
    return `${request.method} ${full}`;
  });
  assert.deepEqual(found.sort(), expected.map(([m, p]) => `${m} ${p}`).sort());
  const deletion = folders[0].item.find(i => i.name === 'Delete knowledge document').request;
  const header = operation(deletion).op.parameters.find(p => p.name === 'Idempotency-Key');
  assert.deepEqual(header, {name:'Idempotency-Key', in:'header', required:true,
    schema:{type:'string', minLength:1, maxLength:64, pattern:'^[A-Za-z0-9._:-]+$'}});
  assert.ok(deletion.header.some(h => h.key === 'Idempotency-Key' && h.value === '{{Idempotency-Key}}'));
  const list = folders[0].item.find(i => i.name === 'List AI conversations');
  assert.equal(list.request.url.query.find(q => q.key === 'type').value, 'AI_CHAT');
});
test('collection and folder variables contain no credential-like values', () => {
  const variables = [...(collection.variable || [])];
  function collect(items) {
    for (const item of items || []) {
      variables.push(...(item.variable || []));
      collect(item.item);
    }
  }
  collect(collection.item);
  for (const v of variables) {
    const value = String(v.value ?? '');
    assert.doesNotMatch(value, /(?:^|[^A-Za-z0-9_-])[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}(?:$|[^A-Za-z0-9_-])/);
    assert.doesNotMatch(value, /(?:^|[^A-Za-z0-9_-])eyJ[A-Za-z0-9_-]*\.eyJ[A-Za-z0-9_-]*\.[A-Za-z0-9_-]+(?:$|[^A-Za-z0-9_-])/);
    assert.doesNotMatch(value, /(?:sk|pk|api[_-]?key|AIza)[-_][A-Za-z0-9_-]{12,}|AIza[A-Za-z0-9_-]{20,}/i);
    if (/token|secret|password|api[_-]?key/i.test(v.key)) { assert.equal(value, '', v.key); assert.equal(v.type, 'secret', v.key); }
  }
});
