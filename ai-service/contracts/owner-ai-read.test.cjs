const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');
const test = require('node:test');
const Ajv = require('ajv');
const read = name => JSON.parse(fs.readFileSync(path.join(__dirname, name), 'utf8'));
const spec = read('owner-ai-read-p0.openapi.json');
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
test('limits and input whitelist', () => {
  validate('SearchRequest',{cursor:null,limit:10},true); validate('SearchRequest',{limit:11},false);
  for (const field of ['userId','role','organizationId','requester','model','promptVersion']) validate('SearchRequest',{limit:10,[field]:'untrusted'},false);
  validate('EventAccessRequest',{eventId:'event-fake-1',action:'READ'},true);
  validate('EventAccessRequest',{eventId:'event-fake-1',action:'READ',userId:'untrusted'},false);
  const decision={allowed:false,reasonCode:'DENIED',visibility:null,revision:null,checkedAt:'2026-11-15T10:00:00Z'};
  validate('EventAccessDecision',decision,true); validate('EventAccessDecision',{...decision,title:'private'},false);
});
test('operations require both credentials and generic errors', () => {
  assert.equal(spec.openapi, '3.1.0');
  assert.equal(spec.components.securitySchemes.serviceJwt.scheme,'bearer');
  assert.equal(spec.components.securitySchemes.executionGrant.name,'X-AI-Execution-Grant');
  assert.equal(Object.keys(spec.paths).length,5);
  for (const [pathName,methods] of Object.entries(spec.paths)) {
    assert.match(pathName,/^\/api\/v1\/internal\/ai-read\//);
    const op=methods.post;
    assert.deepEqual(op.security,[{serviceJwt:[],executionGrant:[]}]);
    assert.match(op.description,/PROPOSED/); assert.match(op.description,/Not routed by Gateway/);
    assert.match(op.description,/introspect authorizationRef on every call/);
    for (const status of ['401','403','404']) assert.equal(op.responses[status].content['application/json'].schema.$ref,'#/components/schemas/Error');
  }
  const error={code:'RESOURCE_NOT_FOUND',message:'Unavailable',correlationId:'fake-correlation',details:[]};
  validate('Error',error,true); validate('Error',{...error,ownerData:'private'},false);
});
