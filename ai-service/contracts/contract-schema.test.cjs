const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');
const test = require('node:test');
const Ajv = require('ajv');
const read = name => JSON.parse(fs.readFileSync(path.join(__dirname, name), 'utf8').replace(/^\uFEFF/, ''));
const chat = read('ai-chat-p0.openapi.json');
const knowledge = read('ai-knowledge-p0.openapi.json');
const internal = read('ai-internal-p0.openapi.json');
function validate(spec, name) {
  const ajv = new Ajv({ allErrors: true, schemaId: 'auto', unknownFormats: 'ignore' });
  for (const [key, schema] of Object.entries(spec.components.schemas)) ajv.addSchema(schema, '#/components/schemas/' + key);
  return ajv.getSchema('#/components/schemas/' + name);
}
function valid(check, data) { assert.equal(check(data), true, JSON.stringify(check.errors)); }
function invalid(check, data) { assert.equal(check(data), false, 'invalid example accepted'); }
const id = '7c2c59d7-77b6-47f8-b537-8930bbd4ba27';
test('chat input and error fixtures', () => {
  const send = validate(chat, 'SendMessageRequest');
  valid(send, read('ai-send-message.example.json'));
  invalid(send, {clientMessageId:id, kind:'TEXT', body:'  '});
  invalid(send, {clientMessageId:id, kind:'TEXT', body:'hello', sender_role:'AI_ASSISTANT'});
  const error = validate(chat, 'Error');
  valid(error, read('ai-input-invalid.example.json'));
  for (const code of ['AI_FEATURE_FORBIDDEN','RESOURCE_NOT_FOUND','IDEMPOTENCY_CONFLICT','AI_QUOTA_EXCEEDED']) valid(error, {code,message:'Unavailable',correlationId:'test',details:[]});
  invalid(error, {code:'AI_FEATURE_FORBIDDEN',message:'Unavailable',correlationId:'test',details:[],stack:'private'});
});
test('knowledge creation and moderation input validation', () => {
  const create = validate(knowledge, 'CreateDocument');
  const base={title:'FAQ',sourceType:'PLATFORM_FAQ',scope:'PLATFORM_PUBLIC',text:'Policy',locale:'vi-VN'};
  valid(create,base);
  invalid(create,{...base,eventId:'event-1'});
  invalid(create,{...base,scope:'EVENT_PUBLIC'});
  valid(create,{...base,scope:'EVENT_PUBLIC',eventId:'event-1',sourceType:'EVENT_FAQ'});
  const review=validate(knowledge,'Review');
  valid(review,{expectedVersion:1,decision:'APPROVE',reason:'Meets policy'});
  invalid(review,{expectedVersion:1,decision:'APPROVE',reason:'short'});
  invalid(review,{expectedVersion:1,decision:'APPROVE',reason:'Meets policy',role:'ADMIN'});
});
test('internal result enforces success and failure shapes', () => {
  const result=validate(internal,'Result');
  const base={schemaVersion:1,eventId:id,runId:id,turnId:id,attempt:1,sourceMessageId:id,status:'SUCCEEDED',completedAt:'2026-11-10T10:00:00Z',version:1,correlationId:'example',causationId:'example'};
  valid(result,{...base,outcome:'INSUFFICIENT_EVIDENCE',answer:'No source found.',citations:[],cards:[],contentAccessRefs:[]});
  invalid(result,base);
  invalid(result,{...base,status:'FAILED',answer:'secret'});
});
test('socket status fixture and monotonic version constraints', () => {
  const schema = read('ai-status.schema.json'); delete schema.$schema;
  const check = new Ajv({allErrors:true,unknownFormats:'ignore'}).compile(schema);
  valid(check,read('ai-status-failed.example.json'));
  invalid(check,{...read('ai-status-failed.example.json'),version:0});
});
test('declared authorization and permission/error responses', () => {
  for (const spec of [chat, knowledge]) {
    assert.deepEqual(spec.security, [{bearerAuth:[]}]);
    assert.equal(spec.components.securitySchemes.bearerAuth.scheme, 'bearer');
  }
  assert.deepEqual(internal.security, [{serviceJwt:[]}]);
  for (const [spec, pathName, method] of [
    [chat,'/conversations/{id}/messages','post'],
    [chat,'/conversations/{id}/ai-runs/{runId}/cancel','post'],
    [knowledge,'/knowledge/documents/{id}/versions/{n}/review','post'],
    [internal,'/internal/v1/ai-context','post'],
    [internal,'/internal/v1/ai-results','post'],
  ]) {
    const responses=spec.paths[pathName][method].responses;
    assert.ok(responses['401'] && (responses['403'] || responses['404']), pathName);
  }
  assert.ok(knowledge.paths['/knowledge/documents/{id}/versions/{n}/review'].post.description.includes('self-review'));
});


test('AI history requires recoverable turns and validated assistant payloads', () => {
  const history = validate(chat, 'HistoryMessage');
  const msg = {id, conversation_id:id, seq:'1', sender_id:'caller', sender_role:'ATTENDEE', client_message_id:id, kind:'TEXT', body:'Hello', payload:null, moderation_status:'CLEAN', created_at:'2026-11-10T10:00:00Z'};
  const run = {id,turnId:id,attempt:1,status:'FAILED',deliveryStatus:'FAILED',version:1,createdAt:'2026-11-10T10:00:00Z',updatedAt:'2026-11-10T10:00:00Z',errorCode:'AI_TIMEOUT',retryable:true};
  invalid(history,msg);
  valid(history,{...msg,aiTurn:{id,currentRun:run,acceptedMessageId:null}});
  const assistant = {...msg,sender_role:'AI_ASSISTANT',payload:{arbitrary:true}};
  invalid(history,assistant);
  valid(history,{...assistant,payload:{schemaVersion:1,turnId:id,runId:id,outcome:'INSUFFICIENT_EVIDENCE',citations:[],cards:[]}});
  invalid(history,{...assistant,payload:{schemaVersion:1,turnId:id,runId:id,outcome:'ANSWERED',citations:[]}});
});

test('each terminal failure requires an error and forbids answer content', () => {
  const result = validate(internal,'Result');
  const base={schemaVersion:1,eventId:id,runId:id,turnId:id,attempt:1,sourceMessageId:id,completedAt:'2026-11-10T10:00:00Z',version:1,correlationId:'example',causationId:'example'};
  for (const status of ['FAILED','CANCELLED','EXPIRED']) {
    invalid(result,{...base,status});
    valid(result,{...base,status,errorCode:status === 'CANCELLED' ? 'AI_CANCELLED' : 'AI_TIMEOUT',retryable:status !== 'CANCELLED'});
    for (const payload of [{answer:'late'},{cards:[]},{citations:[]},{outcome:'ANSWERED'},{contentAccessRefs:[]}]) {
      invalid(result,{...base,status,errorCode:'AI_TIMEOUT',...payload});
    }
  }
  invalid(result,{...base,status:'FAILED',errorCode:''});
  invalid(result,{...base,status:'SUCCEEDED',errorCode:'AI_TIMEOUT',outcome:'ANSWERED',answer:'OK',citations:[],cards:[],contentAccessRefs:[]});
});


test('document summary is owner-scoped metadata and excludes document content', () => {
  const check=validate(knowledge,'DocumentSummary');
  const summary=read('document-summary.example.json');
  valid(check,summary);
  invalid(check,{...summary,text:'private source'});
  invalid(check,{...summary,checksum:'123'});
  invalid(check,{...summary,ownerRef:'private-owner'});
  invalid(check,{...summary,reviewReason:'private review'});
  assert.match(knowledge.paths['/knowledge/documents'].get.description,/before pagination/);
  const {version,...missingVersion}=summary;
  invalid(check,missingVersion);
});


test('result acknowledgement accepts only terminal delivery decisions', () => {
  const ack=validate(internal,'AckRequest');
  valid(ack,{resultEventId:id,deliveryStatus:'COMMITTED',messageId:id});
  valid(ack,{resultEventId:id,deliveryStatus:'SUPPRESSED'});
  invalid(ack,{resultEventId:id,deliveryStatus:'PENDING'});
  invalid(ack,{resultEventId:id,deliveryStatus:'FAILED'});
});


test('redacted history is content-free and separate from run status', () => {
  const check=validate(chat,'HistoryMessage');
  const msg=read('history-redacted.example.json');
  valid(check,msg);
  invalid(check,{...msg,body:'withdrawn content'});
  invalid(check,{...msg,payload:{schemaVersion:1,turnId:id,runId:id,outcome:'ANSWERED',citations:[],cards:[]}});
  invalid(check,{...msg,preview:'withdrawn content'});
  invalid(check,{...msg,searchSnippet:'withdrawn content'});
});

test('terminal statuses enforce error mapping and retryability', () => {
  const check=validate(internal,'Result');
  const cancelled=read('terminal-cancelled.example.json');
  valid(check,cancelled);
  invalid(check,{...cancelled,errorCode:'AI_TIMEOUT'});
  invalid(check,{...cancelled,retryable:true});
  valid(check,{...cancelled,status:'EXPIRED',errorCode:'AI_TIMEOUT',retryable:true});
  invalid(check,{...cancelled,status:'EXPIRED',errorCode:'AI_CANCELLED'});
  valid(check,{...cancelled,status:'FAILED',errorCode:'AI_TIMEOUT',retryable:true});
  invalid(check,{...cancelled,status:'FAILED',errorCode:'AI_CANCELLED'});
});

test('context refs are at most one opaque Event with no extra fields', () => {
  const check=validate(internal,'ContextRef');
  valid(check,read('context-ref.example.json'));
  invalid(check,{type:'EVENT',eventId:''});
  invalid(check,{type:'EVENT',eventId:'  '});
  invalid(check,{type:'ORDER',eventId:'abc'});
  invalid(check,{type:'EVENT',eventId:'abc',requester:'untrusted'});
  const dispatch=validate(internal,'Dispatch');
  const base={schemaVersion:1,runId:id,turnId:id,attempt:1,conversationId:id,sourceMessageId:id,requesterRef:'requester',feature:'AI_CHAT',contextRefs:[],authorizationMode:'PUBLIC_RAG',authorizationRef:null,deadlineAt:'2026-11-10T10:01:30Z',promptConfigRef:'version',correlationId:'example',causationId:'example'};
  valid(dispatch,base);
  invalid(dispatch,{...base,contextRefs:[read('context-ref.example.json'),read('context-ref.example.json')]});
  invalid(dispatch,{...base,authorizationMode:'DELEGATED',authorizationRef:null});
});

test('ACK response and delegated grant transport are explicitly described', () => {
  const ack=validate(internal,'AckResponse');
  valid(ack,read('ack-response.example.json'));
  invalid(ack,{resultEventId:id,deliveryStatus:'PENDING'});
  invalid(ack,{resultEventId:id,deliveryStatus:'COMMITTED',answer:'private'});
  const op=internal.paths['/internal/v1/ai-context'].post;
  assert.deepEqual(op.security,[{serviceJwt:[]},{serviceJwt:[],executionGrant:[]}]);
  assert.equal(internal.components.securitySchemes.executionGrant.name,'X-AI-Execution-Grant');
  assert.match(op.description,/DELEGATED: both/);
});


test('run projection and socket status carry terminal error and retryability', () => {
  const check=validate(chat,'RunProjection');
  const base={id,turnId:id,attempt:1,version:1,createdAt:'2026-11-10T10:00:00Z',updatedAt:'2026-11-10T10:00:00Z',deliveryStatus:'SUPPRESSED'};
  valid(check,{...base,status:'CANCELLED',errorCode:'AI_CANCELLED',retryable:false});
  invalid(check,{...base,status:'CANCELLED',errorCode:'AI_CANCELLED',retryable:true});
  invalid(check,{...base,status:'EXPIRED',errorCode:'AI_CANCELLED',retryable:false});
  invalid(check,{...base,status:'FAILED',retryable:true});
  const socketSchema=read('ai-status.schema.json'); delete socketSchema.$schema;
  const eventCheck=new Ajv({allErrors:true,unknownFormats:'ignore'}).compile(socketSchema);
  const event=read('ai-status-failed.example.json');
  invalid(eventCheck,{...event,status:'CANCELLED',errorCode:'AI_CANCELLED',retryable:true});
  valid(eventCheck,{...event,status:'CANCELLED',errorCode:'AI_CANCELLED',retryable:false});
  assert.deepEqual(internal.paths['/internal/v1/ai-context'].post['x-authorization-modes'].DELEGATED.requiredSecurity,['serviceJwt','executionGrant']);
});


test('redaction realtime notification contains no previously visible content', () => {
  const eventSchema=read('ai-message-redacted.schema.json'); delete eventSchema.$schema;
  const check=new Ajv({allErrors:true,unknownFormats:'ignore'}).compile(eventSchema);
  const event=read('ai-message-redacted.example.json');
  valid(check,event);
  invalid(check,{...event,body:'revoked content'});
  invalid(check,{...event,preview:'revoked content'});
  invalid(check,{...event,contentStatus:'AVAILABLE'});
});


// P0 reference model for the recovery contract only. This is not the production FE store.
function recoveryModel() {
  const items = new Map();
  const redacted = new Set();
  let generation = 0;
  let verified = true;
  return {
    requestGeneration: () => generation,
    reconnect() { generation += 1; verified = false; },
    sinceSeqOnly() { /* New-message sync does not revalidate old cached messages. */ },
    onRedacted(id) { redacted.add(id); items.delete(id); },
    historyResponse(requestGeneration, messages, completeRevalidation = false) {
      if (requestGeneration !== generation) return;
      for (const message of messages) {
        if (message.contentStatus === 'REDACTED') { redacted.add(message.id); items.delete(message.id); }
        else if (!redacted.has(message.id)) items.set(message.id, message);
      }
      if (completeRevalidation) verified = true;
    },
    visible(id) { return verified && !redacted.has(id) ? items.get(id) || null : null; },
  };
}
test('contract model: missed redaction while offline is recovered before cached content is reused', () => {
  const model=recoveryModel();
  const available={id,body:'old answer',payload:{schemaVersion:1}};
  model.historyResponse(model.requestGeneration(),[available]);
  assert.equal(model.visible(id).body,'old answer');
  const oldRequest=model.requestGeneration();
  model.reconnect();
  assert.equal(model.visible(id),null);
  model.sinceSeqOnly();
  assert.equal(model.visible(id),null);
  model.historyResponse(oldRequest,[available],true);
  assert.equal(model.visible(id),null);
  model.historyResponse(model.requestGeneration(),[read('history-redacted.example.json')],true);
  assert.equal(model.visible(id),null);
});
test('contract model: REDACTED wins over an AVAILABLE response arriving later', () => {
  const model=recoveryModel();
  const available={id,body:'old answer',payload:{schemaVersion:1}};
  const oldRequest=model.requestGeneration();
  model.historyResponse(oldRequest,[available]);
  model.onRedacted(id);
  model.historyResponse(oldRequest,[available]);
  assert.equal(model.visible(id),null);
});
