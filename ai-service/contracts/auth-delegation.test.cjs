const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');
const test = require('node:test');
const Ajv = require('ajv');
const read = name => JSON.parse(fs.readFileSync(path.join(__dirname, name), 'utf8'));
const spec = read('auth-ai-delegation.openapi.json');
const ajv = new Ajv({allErrors: true, unknownFormats: 'ignore'});
const claims = ajv.compile(read('delegated-access-claims.schema.json'));
const service = ajv.compile(read('service-jwt-claims.schema.json'));
const example = read('auth-delegated-claims.example.json');
function assertGrantTtl(claims) { assert.ok(claims.exp - claims.iat > 0 && claims.exp - claims.iat <= 60); }
const check = name => ajv.compile(spec.components.schemas[name]);
test('delegated claims reject multi-audience, wrong type and missing bindings', () => {
  assert.equal(claims(example), true, JSON.stringify(claims.errors));
  for (const bad of [{...example, aud:['order','ticket']}, {...example, typ:'access'}, {...example, act:undefined}, {...example, run_id:undefined}, {...example, authorization_ref:undefined}, {...example, scopes:[]}, {...example, iss:undefined}, {...example, resource_constraints:undefined}, {...example, resource_constraints:[{resourceType:'order', resourceIds:[]}]}, {...example, resource_constraints:[{resourceType:'order', resourceIds:['fake-order'], extra:true}]}]) assert.equal(claims(bad), false);
  assertGrantTtl(example); assertGrantTtl({...example,exp:example.iat+60}); assert.throws(() => assertGrantTtl({...example,exp:example.iat+61})); assert.throws(() => assertGrantTtl({...example,exp:example.iat}));
  assert.match(read('delegated-access-claims.schema.json').description, /run deadline/);
});
test('service identity is a separate token type', () => {
  const base = {typ:'service',aud:'chat',sub:'fake-ai-service',iat:1,exp:61,jti:'fake-id'};
  assert.equal(service(base), true);
  assert.equal(service({...base,scope:'ai:context:read'}), true);
  assert.equal(service({...base,typ:'access'}), false);
  assert.equal(service({...base,aud:['chat','order']}), false);
});
test('service token requests accept optional scope', () => {
  const validate = check('ServiceTokenRequest');
  const base = {grant_type:'client_credentials',client_id:'chat-service',client_secret:'test-secret',audience:'ai-service'};
  assert.equal(validate(base), true);
  assert.equal(validate({...base,scope:'ai:context:read'}), true);
  assert.equal(validate({...base,scope:''}), false);
  assert.equal(validate({...base,extra:true}), false);
});
test('grant requests are single audience and introspection excludes tokens', () => {
  const grant = check('GrantRequest');
  assert.equal(grant({runId:'fake-run',audience:'order-service',scopes:['order:read']}), true);
  assert.equal(grant({runId:'fake-run',audience:['order','ticket'],scopes:['order:read']}), false);
  assert.equal(grant({runId:'fake-run',audience:'order-service',scopes:['ticket:read']}), false);
  const introspect = check('IntrospectResponse');
  assert.equal(introspect({active:false}), true); assert.equal(introspect({active:false,subjectRef:'private'}), false);
  const value = read('auth-introspection.example.json');
  assert.equal(introspect(value), true);
  assert.equal(introspect({...value,token:'fake'}), false);
  assert.equal(introspect({...value,grantToken:'fake'}), false);
});
test('grant response is explicitly non-cacheable and operations are implementing', () => {
  const response = spec.paths['/ai-authorizations/{id}/grants'].post.responses['200'];
  assert.equal(response.headers['Cache-Control'].required, true);
  assert.equal(response.headers['Cache-Control'].schema.const, 'no-store');
  assert.equal(spec.info.version, '1.0.0'); assert.match(spec.info.description, /IMPLEMENTING/);
  for (const item of Object.values(spec.paths)) assert.match(item.post.description, /Not routed by Gateway/);
  assert.deepEqual(spec.security, [{serviceJwt:[]}]);
  assert.deepEqual(spec.paths['/service-tokens'].post.security, []);
});
