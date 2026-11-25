const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');
const test = require('node:test');
const Ajv = require('ajv');
const read = name => JSON.parse(fs.readFileSync(path.join(__dirname, name), 'utf8').replace(/^\uFEFF/, ''));
const chat = read('ai-chat.openapi.json');
const knowledge = read('ai-knowledge.openapi.json');
const internal = read('ai-internal.openapi.json');
const eventAccess = read('event-access-decision.openapi.json');
function validate(spec, name) {
  const ajv = new Ajv({ allErrors: true, schemaId: 'auto', unknownFormats: 'ignore' });
  for (const [key, schema] of Object.entries(spec.components.schemas)) ajv.addSchema(schema, '#/components/schemas/' + key);
  return ajv.getSchema('#/components/schemas/' + name);
}
function valid(check, data) { assert.equal(check(data), true, JSON.stringify(check.errors)); }
function invalid(check, data) { assert.equal(check(data), false, 'invalid example accepted'); }
test('P3 fixtures and access restrictions', () => {
  for (const [spec, schema, file] of [
    [internal,'ContentAccessCheckRequest','content-access-check-request'], [internal,'ContentAccessCheckResponse','content-access-check-response'],
    [internal,'ContentInvalidationRequest','content-invalidation-request'], [internal,'ContentInvalidationAck','content-invalidation-ack'],
    [eventAccess,'EventAccessDecisionResponse','event-access-decision-allow'], [eventAccess,'EventAccessDecisionResponse','event-access-decision-deny'],
    [knowledge,'DocumentDetail','document-detail'], [knowledge,'DocumentSummary','document-summary'], [knowledge,'Job','knowledge-job'],
    [knowledge,'ReindexAccepted','reindex-accepted'], [chat,'AIAnswerPayload','ai-answer-insufficient-evidence'],
  ]) valid(validate(spec,schema),read(file+'.example.json'));
  const access=read('content-access-check-request.example.json');
  invalid(validate(internal,'ContentAccessCheckRequest'),{refs:[]});
  invalid(validate(internal,'ContentAccessCheckRequest'),{...access,refs:Array(101).fill(access.refs[0])});
  invalid(validate(internal,'ContentAccessCheckRequest'),{...access,refs:[{...access.refs[0],extra:true}]});
  const invalidation=read('content-invalidation-request.example.json');
  const invalidationCheck=validate(internal,'ContentInvalidationRequest');
  invalid(invalidationCheck,{...invalidation,refs:[]});
  invalid(invalidationCheck,{...invalidation,refs:Array(101).fill(invalidation.refs[0])});
  invalid(invalidationCheck,{...invalidation,refs:[{...invalidation.refs[0],revision:'1'}]});
  invalid(invalidationCheck,{...invalidation,reason:'UNKNOWN'});
  invalid(validate(internal,'ContentInvalidationAck'),{accepted:false,redactedCount:0});
  const accessResponse=read('content-access-check-response.example.json');
  invalid(validate(internal,'ContentAccessCheckResponse'),{...accessResponse,results:[{...accessResponse.results[0],available:true,reasonCode:'UNKNOWN'}]});
  const eventReq=validate(eventAccess,'EventAccessDecisionRequest');
  valid(eventReq,{eventId:'00000000-0000-4000-8000-000000000001',action:'RAG_READ_PUBLIC'});
  invalid(eventReq,{eventId:'00000000-0000-4000-8000-000000000001',action:'RAG_READ_PUBLIC',actingUserRef:'user'});
  invalid(eventReq,{eventId:'00000000-0000-4000-8000-000000000001',action:'KNOWLEDGE_MANAGE'});
  valid(eventReq,{eventId:'00000000-0000-4000-8000-000000000001',action:'KNOWLEDGE_MANAGE',actingUserRef:'user'});
  const deny=read('event-access-decision-deny.example.json');
  invalid(validate(eventAccess,'EventAccessDecisionResponse'),{...deny,ownerRef:'private'});
  const allow=read('event-access-decision-allow.example.json');
  invalid(validate(eventAccess,'EventAccessDecisionResponse'),{...allow,ownerRef:null});
  invalid(validate(eventAccess,'EventAccessDecisionResponse'),{...allow,action:'RAG_READ_PUBLIC'});
  for(const name of ['DocumentDetail','DocumentSummary']) { const item=read((name==='DocumentDetail'?'document-detail':'document-summary')+'.example.json'); invalid(validate(knowledge,name),{...item,review:{canReview:true}}); invalid(validate(knowledge,name),{...item,review:{...item.review,extra:true}}); }
  assert.equal(read('ai-answer-insufficient-evidence.example.json').outcome,'INSUFFICIENT_EVIDENCE');
  assert.deepEqual(read('ai-answer-insufficient-evidence.example.json').citations,[]);
  for(const path of ['/knowledge/documents','/knowledge/documents/{id}/versions','/knowledge/documents/{id}/versions/{n}/submit']) assert.match(knowledge.paths[path].post.responses['503'].description,/AI_KNOWLEDGE_ENCRYPTION_UNAVAILABLE.*retryable=false/);
});
const id = '7c2c59d7-77b6-47f8-b537-8930bbd4ba27';
test('AI chat send success, replay, conflict and quota response contracts', () => {
  const check = validate(chat, 'SendMessageResponse');
  const success = read('ai-send-success.example.json');
  const replay = read('ai-send-replay.example.json');
  valid(check, success);
  valid(check, replay);
  assert.deepEqual(replay.message, success.message);
  assert.deepEqual(replay.aiRun, success.aiRun);
  valid(validate(chat, 'Error'), read('idempotency-conflict.example.json'));
  invalid(check, {...success, aiRun:{...success.aiRun,status:'FAILED'}});
  for (const path of ['/conversations/{id}/messages', '/conversations/{id}/ai-runs/{runId}/retry']) {
    const header = chat.paths[path].post.responses['429'].headers['Retry-After'];
    assert.equal(header.required, true);
    assert.equal(header.schema.minimum, 1);
  }
});
test('chat input and error fixtures', () => {
  const send = validate(chat, 'SendMessageRequest');
  valid(send, read('ai-send-message.example.json'));
  invalid(send, {clientMessageId:id, kind:'TEXT', body:'  '});
  invalid(send, {clientMessageId:id, kind:'TEXT', body:'hello', sender_role:'AI_ASSISTANT'});
  // AC-04: the client may not supply payload, identity or model configuration.
  for (const extra of [{payload:{outcome:'ANSWERED'}},{requester:'other-user'},{userId:id},{model:'any-model'},{promptVersion:'v9'}]) {
    invalid(send, {clientMessageId:id, kind:'TEXT', body:'hello', ...extra});
  }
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


// Reference model for the recovery contract only. This is not the production FE store.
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

test('MVP-1 usage operations and contract fixtures', () => {
  const usage = validate(knowledge, 'Usage');
  const u = read('usage-me.example.json');
  valid(usage, u);
  invalid(usage, {...u, estimatedCost: 0.012});
  invalid(usage, {...u, remainingRuns: -1});
  const me = knowledge.paths['/usage/me'].get;
  assert.deepEqual(me.parameters.map(p => p.name), ['period']);
  assert.deepEqual(me.parameters[0].schema.enum, ['DAY', 'MONTH']);
  assert.equal(me.parameters[0].schema.default, 'DAY');
  const admin = knowledge.paths['/admin/usage'].get;
  assert.match(admin.description, /31 days/);
  assert.deepEqual(admin.parameters.map(p => p.name), ['from','to','feature','provider','cursor']);
  for (const op of [me, admin]) assert.ok(op.responses['401'] && op.responses['403'] && op.responses['422']);
  const page = validate(knowledge, 'UsageAggregatePage');
  valid(page, {items:[{feature:'rag',requestCount:1}],hasMore:false,nextCursor:null});
  invalid(page, {items:[{prompt:'private'}],hasMore:false,nextCursor:null});
  const capabilities = validate(knowledge, 'Capabilities');
  const caps = read('capabilities-personal-tools-disabled.example.json');
  valid(capabilities, caps);
  assert.equal(caps.features.personalTools.enabled, false);
  assert.ok(caps.features.personalTools.reasonCode);
  assert.deepEqual(Object.keys(caps.features).sort(), ['aiChat','rag','personalTools','copilot','knowledge','recommendations','sentiment','forecasting','pricing','handover','aiAssistedReply'].sort());
  assert.deepEqual(Object.keys(caps.limits).sort(), ['messageMaxChars','briefMaxChars','maxActiveRunsPerUser','pollingInitialMs','pollingMaxMs'].sort());
  invalid(capabilities, {...caps,limits:{...caps.limits,extra:1}});
  invalid(capabilities, {...caps,features:{...caps.features,extra:{enabled:true,reasonCode:null}}});
  const result = validate(internal, 'Result');
  const rag = read('ai-result-rag-success.example.json');
  valid(result, rag);
  assert.ok(rag.citations.length && rag.contentAccessRefs.length);
  assert.notEqual(rag.turnId, rag.runId);
  assert.notEqual(rag.sourceMessageId, rag.runId);
  assert.equal(rag.contentAccessRefs[0].resourceId, rag.citations[0].documentId);
  invalid(result, {...rag,contentAccessRefs:[{...rag.contentAccessRefs[0],accessScope:123}]});
  const failed = read('ai-output-invalid.example.json');
  valid(result, failed);
  assert.equal(failed.errorCode, 'AI_OUTPUT_INVALID');
  invalid(result, {...failed,answer:'invalid output'});
  const history = validate(chat, 'HistoryMessage');
  const h = read('ai-history-citations.example.json');
  valid(history,h);
  assert.ok(h.payload.citations.length);
  assert.equal(h.payload.turnId, rag.turnId);
  assert.equal(h.payload.runId, rag.runId);
  assert.deepEqual(h.payload.citations, rag.citations);
  invalid(history,{...h,payload:{...h.payload,citations:[{...h.payload.citations[0],documentVersion:0}]}});
  const citation = validate(knowledge, 'Citation');
  const withdrawn = read('citation-withdrawn.example.json');
  valid(citation,withdrawn);
  assert.equal(withdrawn.availability,'WITHDRAWN');
  invalid(citation,{...withdrawn,availability:'UNKNOWN'});
  const projection = validate(chat,'RunProjection');
  const cancelled = read('ai-cancelled-suppressed.example.json');
  valid(projection,cancelled);
  assert.equal(cancelled.status,'CANCELLED');
  assert.equal(cancelled.deliveryStatus,'SUPPRESSED');
  invalid(projection,{...cancelled,errorCode:'AI_TIMEOUT'});
  const error = validate(chat,'Error');
  for (const [file,code] of [['resource-not-found','RESOURCE_NOT_FOUND'],['idempotency-conflict','IDEMPOTENCY_CONFLICT'],['ai-quota-exceeded','AI_QUOTA_EXCEEDED'],['ai-result-already-committed','AI_RESULT_ALREADY_COMMITTED']]) {
    const fixture = read(file+'.example.json');
    valid(error,fixture);
    assert.equal(fixture.code,code);
    invalid(error,{...fixture,stack:'private'});
  }
});

test('AC-58: archive binds to conversation.version, retry/cancel bind to run.version', () => {
  const conversation = validate(chat, 'ConversationAI');
  const conv = {id, type:'AI_CHAT', context:null, locale:'vi-VN', aiLifecycle:'ARCHIVED', version:3, createdAt:'2026-11-10T10:00:00Z', updatedAt:'2026-11-10T10:05:00Z'};
  valid(conversation, conv);
  invalid(conversation, {...conv, version:0});
  const {version, ...noVersion} = conv;
  invalid(conversation, noVersion);
  const ref = (op, code) => op.responses[code].content['application/json'].schema.$ref;
  const archive = chat.paths['/ai/conversations/{id}/archive'].post;
  assert.equal(ref(archive, '200'), '#/components/schemas/ConversationAI');
  const retry = chat.paths['/conversations/{id}/ai-runs/{runId}/retry'].post;
  assert.equal(ref(retry, '202'), '#/components/schemas/RunProjection');
  const cancel = chat.paths['/conversations/{id}/ai-runs/{runId}/cancel'].post;
  assert.equal(ref(cancel, '200'), '#/components/schemas/RunProjection');
  for (const op of [archive, retry, cancel]) {
    assert.equal(op.requestBody.content['application/json'].schema.$ref, '#/components/schemas/ExpectedVersion');
    assert.ok(op.responses['409'], op.operationId + ' must declare 409 for a stale version');
  }
  const expected = validate(chat, 'ExpectedVersion');
  invalid(expected, {expectedVersion:0});
  invalid(expected, {expectedVersion:1, runVersion:1});
});

test('API section 14: partial handover keeps the target ID and never claims delivery', () => {
  const handover = validate(chat, 'Handover');
  const partial = read('handover-partial.example.json');
  valid(handover, partial);
  assert.equal(partial.status, 'CONVERSATION_CREATED');
  assert.ok(partial.targetConversationId);
  assert.equal(partial.targetMessageId, null);
  assert.equal(partial.messageSent, false);
  invalid(handover, {...partial, targetConversationId:null});
  invalid(handover, {...partial, messageSent:true});
  invalid(handover, {...partial, status:'DELIVERED'});
  valid(handover, {...partial, status:'DELIVERED', messageSent:true, targetMessageId:id, version:3});
  invalid(handover, {...partial, status:'PENDING'});
  valid(handover, {...partial, status:'PENDING', targetConversationId:null, version:1});
  invalid(handover, {...partial, status:'FAILED'});
  valid(handover, {...partial, status:'FAILED', errorCode:'HANDOVER_SEND_FAILED'});
  invalid(handover, {...partial, summary:'private summary'});
});

test('quota check contract enforces request and decision shapes', () => {
  const request = validate(internal, 'QuotaCheckRequest');
  valid(request, {requesterRef:'user'});
  invalid(request, {requesterRef:'user', role:'admin'});
  invalid(request, {requesterRef:''});
  const check = validate(internal, 'QuotaCheckResponse');
  const denied = read('quota-check.example.json');
  valid(check, denied);
  valid(check, {allowed:true,code:null,reason:null,retryAfterSeconds:null,resetAt:null});
  invalid(check, {...denied,allowed:true});
  invalid(check, {...denied,code:'AI_CONCURRENCY_LIMIT'});
  invalid(check, {...denied,retryAfterSeconds:0});
  invalid(check, {...denied,resetAt:'2026-11-18T00:00:00+00:00'});
  const op = internal.paths['/internal/v1/quota-checks'].post;
  for (const status of ['200','401','403','422','503']) assert.ok(op.responses[status]);
});

test('chat-service ai:status builder matches the socket schema in every run state', () => {
  // The real builder every Chat emit site uses (projection.js is dependency-free).
  const { runProjection, aiStatusEvent } = require('../../chat-service/src/ai/projection');
  const schema = read('ai-status.schema.json'); delete schema.$schema;
  const check = new Ajv({allErrors:true,unknownFormats:'ignore'}).compile(schema);
  const row = {id, turn_id:id, attempt:1, version:1, created_at:'2026-11-17T10:00:00Z', updated_at:'2026-11-17T10:00:01Z',
    deadline_at:'2026-11-17T10:01:30Z', error_code:null, retryable:null};
  const states = [
    {execution_status:'QUEUED', delivery_status:'PENDING'},
    {execution_status:'RUNNING', delivery_status:'PENDING'},
    {execution_status:'SUCCEEDED', delivery_status:'COMMITTED'},
    {execution_status:'FAILED', delivery_status:'FAILED', error_code:'AI_PROVIDER_UNAVAILABLE', retryable:true},
    {execution_status:'CANCELLED', delivery_status:'SUPPRESSED', error_code:'AI_CANCELLED', retryable:false},
    {execution_status:'EXPIRED', delivery_status:'SUPPRESSED', error_code:'AI_TIMEOUT', retryable:true}];
  for (const state of states) {
    const event = aiStatusEvent(id, runProjection({...row, ...state}));
    valid(check, event);
    for (const value of Object.values(event)) assert.notEqual(value, null);
  }
  // The pre-fix shape (explicit nulls) is what the schema rejects.
  invalid(check, {...aiStatusEvent(id, runProjection({...row, execution_status:'QUEUED', delivery_status:'PENDING'})), errorCode:null, retryable:null});
});

test('P4 handover consent, cards and delegated access', () => {
  const request=validate(chat,'HandoverRequest');
  const handover={eventId:id,topic:'TICKET_INFO',summary:'Help with ticket',shareSummary:true};
  valid(request,handover); invalid(request,{...handover,shareSummary:false});
  const {shareSummary,...missing}=handover; invalid(request,missing);
  const op=chat.paths['/conversations/{id}/handover'].post;
  assert.ok(op.parameters.some(p=>p.name==='Idempotency-Key' && p.required));
  for (const status of ['200','201','409','422','429']) assert.ok(op.responses[status]);
  assert.ok(chat.paths['/conversations/{id}/handovers/{operationId}'].get);
  assert.match(chat.paths['/conversations/{id}/messages'].post.responses['503'].description,/AI_AUTHORIZATION_UNAVAILABLE/);
  const payload=read('ai-answer-cards.example.json'); valid(validate(chat,'AIAnswerPayload'),payload);
  for (const spec of [chat,internal]) {
    const check=validate(spec,'ResourceCard'); for (const card of payload.cards) valid(check,card);
    invalid(check,{...payload.cards[0],routeKey:'EXTERNAL'});
    invalid(check,{...payload.cards[0],routeParams:{registrationId:'https://example.com',ticketId:'ticket-1'}});
    valid(check,{...payload.cards[0],type:'ORDER',routeKey:'ORDER_DETAILS',routeParams:{registrationId:'registration-1'}});
  }
  const context=internal.paths['/internal/v1/ai-context'].post;
  assert.deepEqual(context.security,[{serviceJwt:[]},{serviceJwt:[],executionGrant:[]}]);
  assert.match(context.description,/aud=chat-service, scope=chat:context:read/);
  assert.match(internal.components.schemas.ContextResult.properties.accessVersion.description,/delegated:<integer>/);
  const access=read('content-access-check-request.example.json');
  const {subjectId,...withoutSubject}=access; invalid(validate(internal,'ContentAccessCheckRequest'),withoutSubject);
  const resultRef=internal.components.schemas.Result.properties.contentAccessRefs.items;
  const refCheck=new Ajv({allErrors:true}).compile(resultRef);
  for (const owner of ['ai-service','event-service','order-service','ticket-service']) for (const accessScope of ['PUBLIC','OWNER']) valid(refCheck,{...access.refs[0],owner,accessScope});
  invalid(refCheck,{...access.refs[0],owner:'unknown',accessScope:'PUBLIC'});
  invalid(refCheck,{...access.refs[0],accessScope:'unknown'});
});
