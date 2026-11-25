const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');
const test = require('node:test');
const Ajv = require('ajv');
const read = name => JSON.parse(fs.readFileSync(path.join(__dirname, name), 'utf8'));
const spec = read('owner-ai-read.openapi.json');
const ajv = new Ajv({allErrors:true, schemaId:'auto', unknownFormats:'ignore'});
for (const [name, schema] of Object.entries(spec.components.schemas)) ajv.addSchema(schema, '#/components/schemas/' + name);
const validate = (name, data, expected) => { const check=ajv.getSchema('#/components/schemas/' + name); assert.equal(check(data), expected, JSON.stringify(check.errors)); };
const order=read('owner-order.example.json'), ticket=read('owner-ticket.example.json'), event=read('owner-event.example.json');
test('fixtures and owner status', () => {
  for (const [name, data] of [['Order',order],['Ticket',ticket],['EventPublicDetailResponse',event]]) validate(name,data,true);
  assert.equal(order.status,'CONFIRMED');
  for (const status of ['CONFIRMED','PAID','OWNER_FUTURE_STATUS']) validate('Order',{...order,status},true);
  const page={items:[],hasMore:false,nextCursor:null,asOf:'2026-11-15T10:02:00Z'};
  for (const [name,item] of [['OrderSearchResponse',order],['TicketSearchResponse',ticket],['EventPublicSearchResponse',event]]) validate(name,{...page,items:[item]},true);
});
test('forbidden fields are rejected including nested DTOs', () => {
  for (const field of ['qrCodeToken','ticketCode','qrImageUrl','paymentUrl','attendeeEmail','attendeeName','notes','coupon']) {
    for (const [name,data] of [['Order',order],['Ticket',ticket],['EventPublic',event]]) validate(name,{...data,[field]:'forbidden'},false);
    validate('Order',{...order,tickets:[{...ticket,[field]:'forbidden'}]},false);
    validate('EventPublic',{...event,schedule:[{...event.schedule[0],[field]:'forbidden'}]},false);
  }
});
test('filters and input whitelist', () => {
  for (const [name, filters] of [['OrderSearchRequest',{timeframe:'PAST'}],['TicketSearchRequest',{registrationId:'registration-1',eventId:'event-1'}],['EventSearchRequest',{query:'music',city:'Hanoi',category:'music',fromDate:'2026-11-25'}]]) {
    validate(name,{...filters,limit:10},true); validate(name,{...filters,limit:11},false);
    for (const field of ['userId','role','organizationId','requester','model','promptVersion']) validate(name,{...filters,[field]:'untrusted'},false);
  }
  validate('EventSearchRequest',{query:'x'.repeat(101)},false);
  validate('OrderSearchRequest',{timeframe:'INVALID'},false);
});
test('operations require both credentials and generic errors', () => {
  assert.equal(spec.openapi, '3.1.0'); assert.equal(spec.info.version, '1.0.0');
  assert.equal(spec.components.securitySchemes.executionGrant.name,'X-AI-Execution-Grant');
  const checks=Object.entries(spec.paths).filter(([p]) => p.endsWith('/ownership-checks'));
  const tools=Object.entries(spec.paths).filter(([p]) => !p.endsWith('/ownership-checks'));
  assert.equal(tools.length,6); assert.equal(checks.length,2);
  assert.deepEqual(tools.map(([p])=>p).sort(), ['orders/search','orders/{id}','tickets/search','tickets/{id}','events/search','events/{id}'].map(p=>'/api/v1/internal/ai-read/'+p).sort());
  for (const [pathName,methods] of tools) {
    const op=methods.post;
    assert.deepEqual(op.security,[{serviceJwt:[],executionGrant:[]}]);
    assert.match(op.description,/Not routed by Gateway/); assert.match(op.description,/introspect authorizationRef on every call/);
    const owner=pathName.split('/')[5].replace(/s$/, '');
    assert.ok(op.description.includes(`service JWT aud=${owner}-service, scope=${owner}:ai-read`));
    assert.ok(op.description.includes(`grant scope=${owner}:read`));
    for (const status of ['401','403','404']) assert.equal(op.responses[status].content['application/json'].schema.$ref,'#/components/schemas/Error');
  }
  for (const [pathName,methods] of checks) { const owner=pathName.split('/')[5].replace(/s$/, ''); assert.deepEqual(methods.post.security,[{serviceJwt:[]}]); assert.match(methods.post.description,/owned=false/); assert.ok(methods.post.description.includes(`JWT aud=${owner}-service, scope=${owner}:ai-ownership`)); }
  const id='00000000-0000-4000-8000-000000000001';
  validate('OwnershipCheckRequest',{subjectId:id,ids:[id]},true); validate('OwnershipCheckRequest',{subjectId:id,ids:[]},false); validate('OwnershipCheckRequest',{subjectId:id,ids:Array(51).fill(id)},false);
  validate('OwnershipCheckResponse',{results:[{id,owned:false}]},true);
  const error={code:'RESOURCE_NOT_FOUND',message:'Unavailable',correlationId:'fake-correlation',details:[]};
  validate('Error',error,true); validate('Error',{...error,ownerData:'private'},false);
});
test('search fixtures and transferred ticket privacy', () => {
  validate('OrderSearchResponse',read('owner-order-search.example.json'),true);
  validate('TicketSearchResponse',read('owner-ticket-search.example.json'),true);
  assert.equal(ticket.recipientEmailMasked,'b***@gmail.com');
  validate('Ticket',{...ticket,recipientEmailMasked:'bao@gmail.com'},false);
  for (const field of ['holderEmail','holderPhone','attendeeEmail']) { validate('Ticket',{...ticket,[field]:'bao@gmail.com'},false); validate('Order',{...order,tickets:[{...ticket,[field]:'bao@gmail.com'}]},false); }
  for (const field of ['transferredAt','recipientName','recipientEmailMasked']) { const copy={...ticket}; delete copy[field]; validate('Ticket',copy,false); }
});
