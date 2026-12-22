const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');
const test = require('node:test');
const Ajv = require('ajv');

const read = (name) => JSON.parse(fs.readFileSync(path.join(__dirname, name), 'utf8'));
const copilot = read('ai-copilot.openapi.json');
const owner = read('event-owner-save.openapi.json');
const access = read('event-access-decision.openapi.json');
const generationPath = '/api/v1/ai/organizer/generations';
const settingsPath = '/api/v1/admin/settings/ai';
const eventPath = '/api/v1/organizer/events';
const json = 'application/json';
const schemaRef = (name) => '#/components/schemas/' + name;
const constraints = {
  EVENT_DRAFT: 'audience maxAttendees startDate endDate venue address city eventFormat tone existingContent',
  DESCRIPTION: 'audience eventFormat tone existingContent',
  SCHEDULE: 'startDate endDate eventFormat maxItems existingContent',
  TIMELINE: 'startDate endDate maxItems existingContent',
  CHECKLIST: 'startDate eventFormat maxAttendees maxItems existingContent',
  BANNER: 'audience eventFormat city tone existingContent',
  MARKETING_EMAIL: 'audience tone existingContent',
  MARKETING_SOCIAL: 'audience tone existingContent',
  ANNOUNCEMENT: 'audience tone existingContent',
};

function validator(spec) {
  const ajv = new Ajv({allErrors: true, format: 'full'});
  ajv.addFormat('int64', {type: 'number', validate: Number.isInteger});
  for (const [name, schema] of Object.entries(spec.components.schemas)) {
    ajv.addSchema(schema, schemaRef(name));
  }
  return (schema) => typeof schema === 'string'
    ? ajv.getSchema(schemaRef(schema))
    : ajv.compile(schema);
}

const checkCopilot = validator(copilot);
const checkOwner = validator(owner);
const checkAccess = validator(access);
const fixture = (name) => read('copilot-' + name + '.example.json');

function valid(check, data, label) {
  assert.equal(check(data), true, label + ' ' + JSON.stringify(check.errors));
}

function invalid(check, data, label) {
  assert.equal(check(data), false, label);
}

function assertNoContacts(value, label) {
  if (typeof value === 'number') {
    assert.ok(Math.abs(value) < 1_000_000 || !Number.isInteger(value), label);
  }
  if (typeof value === 'string') {
    assert.doesNotMatch(value, /[^\s<>@]+@[^\s<>@]+\.[^\s<>@]+/, label);
    const text = value
      .replace(/\b[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\b/gi, '')
      .replace(/\b\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?Z\b/g, '');
    assert.doesNotMatch(text, /(?<!\w)\+?(?:\(?\d\)?[ .-]*){6,14}\d(?!\w)/, label);
  } else if (value && typeof value === 'object') {
    for (const [key, child] of Object.entries(value)) {
      assert.doesNotMatch(key, /^(?:email|e-mail|phone|phoneNumber|telephone|mobile)$/i, label);
      assertNoContacts(child, label);
    }
  }
}

function rejectUnknownAtEveryObject(check, data, label) {
  const copy = structuredClone(data);
  function visit(node) {
    if (Array.isArray(node)) {
      for (const entry of node) visit(entry);
    } else if (node && typeof node === 'object') {
      node.unexpectedField = true;
      invalid(check, copy, label + ' accepted an unknown field');
      delete node.unexpectedField;
      for (const value of Object.values(node)) visit(value);
    }
  }
  visit(copy);
}

test('every Copilot fixture matches its HTTP schema and excludes contacts and unknown fields', () => {
  const checked = new Set();
  for (const [spec, validatorFor] of [[copilot, checkCopilot], [owner, checkOwner]]) {
    for (const [route, pathItem] of Object.entries(spec.paths)) {
      for (const [method, operation] of Object.entries(pathItem)) {
        for (const payload of [operation.requestBody, ...Object.values(operation.responses)]) {
          const media = payload?.content?.[json];
          for (const [name, example] of Object.entries(media?.examples || {})) {
            const file = example.externalValue?.replace(/^\.\//, '');
            const value = file ? read(file) : example.value;
            const label = file || method + ' ' + route + ' ' + name;
            const check = validatorFor(media.schema);
            valid(check, value, label);
            rejectUnknownAtEveryObject(check, value, label);
            assertNoContacts(value, label);
            if (file) checked.add(file);
          }
        }
      }
    }
  }
  assert.deepEqual([...checked].sort(), fs.readdirSync(__dirname)
    .filter((name) => /^copilot-.+\.example\.json$/.test(name)).sort());
  for (const type of Object.keys(constraints)) {
    const example = fixture(type.toLowerCase().replaceAll('_', '-'));
    assert.equal(example.type, type);
    assert.equal(example.status, 'SUCCEEDED');
  }
  assert.throws(() => assertNoContacts('contact sample@example.invalid', 'email probe'));
  assert.throws(() => assertNoContacts('call +84 (90) 123-4567', 'phone probe'));
});

test('create generation uses the exact nine type-specific constraint allowlists', () => {
  assert.deepEqual(copilot.components.schemas.GenerationType.enum, Object.keys(constraints));
  const create = checkCopilot('CreateGeneration');
  const fields = {
    audience: 'Participants', maxAttendees: 12, startDate: '2026-12-05T02:00:00Z',
    endDate: '2026-12-05T03:00:00Z', venue: 'Workshop', address: 'Art Center',
    city: 'Huế', eventFormat: 'OFFLINE', tone: 'Warm', maxItems: 30, existingContent: 'Draft',
  };
  for (const [type, allowlist] of Object.entries(constraints)) {
    const base = {type, brief: 'Draft an art workshop.', locale: 'vi-VN', timezone: 'Asia/Ho_Chi_Minh'};
    const allowed = allowlist.split(' ');
    valid(create, base, type);
    valid(create, {...base, constraints: {}}, type);
    valid(create, {...base, constraints: Object.fromEntries(allowed.map((field) => [field, fields[field]]))}, type);
    for (const field of Object.keys(fields).filter((field) => !allowed.includes(field))) {
      invalid(create, {...base, constraints: {[field]: fields[field]}}, type + ' allows ' + field);
    }
    for (const field of ['requester', 'role', 'model', 'promptVersion', 'provider', 'contacts']) {
      invalid(create, {...base, [field]: 'caller supplied'});
      invalid(create, {...base, constraints: {[field]: 'caller supplied'}});
    }
    valid(create, {...base, brief: 'a'.repeat(8000)});
    invalid(create, {...base, brief: 'a'.repeat(8001)});
    invalid(create, {...base, brief: ''});
  }
  const schedule = {type: 'SCHEDULE', brief: 'Draft a schedule.', locale: 'vi-VN', timezone: 'Asia/Ho_Chi_Minh'};
  for (const maxItems of [0, 1.5, 31, '30']) invalid(create, {...schedule, constraints: {maxItems}});
});

test('artifacts obey their type, generation state and banner and schedule limits', () => {
  const check = checkCopilot('Generation');
  const banner = fixture('banner');
  assert.equal(banner.artifact.images.length, 3);
  assert.ok(banner.warnings.some(({code}) => code === 'SAFETY_FILTERED'));
  for (const image of banner.artifact.images) {
    assert.equal(image.url, generationPath + '/' + banner.id + '/images/' + image.imageId);
    assert.equal(image.expiresAt, banner.expiresAt);
  }
  invalid(check, {...banner, warnings: []});
  invalid(check, {...banner, artifact: {...banner.artifact, images: []}});
  invalid(check, {...banner, artifact: {...banner.artifact, images: Array(5).fill(banner.artifact.images[0])}});
  invalid(check, {...banner, artifact: {...banner.artifact, aiGenerated: false}});
  invalid(check, {...banner, artifact: {...banner.artifact, provider: 'other'}});
  invalid(check, {...banner, artifact: {...banner.artifact, images: [{...banner.artifact.images[0], url: '/private.png'}]}});
  invalid(check, {...banner, artifact: null});
  invalid(check, {...banner, type: 'DESCRIPTION'});
  invalid(check, {...banner, status: 'RUNNING'});
  const schedule = fixture('schedule');
  invalid(check, {...schedule, artifact: {items: Array(31).fill(schedule.artifact.items[0])}});
  const failed = fixture('failed');
  assert.equal(failed.errorCode, 'AI_OUTPUT_INVALID');
  assert.equal(failed.retryable, true);
  assert.equal(fixture('queued').status, 'QUEUED');
  assert.equal(fixture('cancelled').status, 'CANCELLED');
  const retry = fixture('retry-accepted');
  assert.notEqual(retry.id, failed.id);
  assert.equal(retry.retryOf, failed.id);
});

test('settings only accept the banner integer setting encoded as a string', () => {
  const check = checkCopilot('AiSetting');
  const current = fixture('admin-settings-post');
  for (const settingValue of ['1', '10']) valid(check, {...current, settingValue});
  for (const settingValue of ['0', '11', '1.5', 5]) invalid(check, {...current, settingValue});
  invalid(check, {...current, settingKey: 'AI_IMAGE_GOOGLE_ENABLED'});
  invalid(check, {...current, valueType: 'boolean'});
  invalid(checkCopilot('AiSettings'), [{...current, settingKey: 'AI_IMAGE_GOOGLE_ENABLED'}]);
});

test('public Copilot operations declare bearer auth, replay, error and header contracts', () => {
  assert.equal(copilot.openapi, '3.1.0');
  assert.deepEqual(copilot.security, [{bearerAuth: []}]);
  assert.equal(copilot.components.securitySchemes.bearerAuth.scheme, 'bearer');
  const expected = [
    [generationPath, 'post', [200, 202, 403, 409, 422, 429, 503]],
    [generationPath + '/backgrounds', 'put', [201, 403, 413, 422, 429]],
    [generationPath + '/backgrounds/{backgroundId}', 'get', [200, 403, 404]],
    [generationPath + '/quota', 'get', [200, 403, 503]],
    [generationPath + '/preview', 'post', [200, 403, 422, 503]],
    [generationPath + '/{id}', 'get', [200, 404, 410]],
    [generationPath + '/{id}/cancel', 'post', [200, 409]],
    [generationPath + '/{id}/retry', 'post', [200, 202, 409, 410]],
    [generationPath + '/{id}/images/{imageId}', 'get', [200, 404, 410]],
    [settingsPath, 'get', [200, 403]],
    [settingsPath, 'post', [200, 403, 422]],
  ];
  assert.equal(Object.values(copilot.paths).flatMap(Object.keys).length, expected.length);
  for (const [route, method, statuses] of expected) {
    const {parameters, responses} = copilot.paths[route][method];
    for (const status of statuses) assert.ok(responses[status], method + ' ' + route + ' ' + status);
    if (route === generationPath + '/preview') {
      assert.ok(!parameters?.some(p => p.name === 'Idempotency-Key'));
    } else if (method === 'post') assert.ok(parameters.some(({name, required}) => name === 'Idempotency-Key' && required));
    if (responses[202]) assert.equal(responses[202].headers.Location.required, true);
  }
  const image = copilot.paths[generationPath + '/{id}/images/{imageId}'].get.responses[200];
  assert.deepEqual(Object.keys(image.content), ['image/png', 'image/jpeg']);
  const quota = copilot.paths[generationPath].post.responses[429];
  assert.equal(quota.headers['Retry-After'].required, true);
  const check = checkCopilot('QuotaExceeded');
  const sample = fixture('banner-quota');
  valid(check, {...sample, details: [{...sample.details[0], reason: 'DAILY_RUN_LIMIT'}]});
  invalid(check, {...sample, details: [{field: 'quota', reason: 'BANNER_DAILY_LIMIT'}]});
  invalid(check, {...sample, details: [{...sample.details[0], reason: 'IMAGE_SYSTEM_QUOTA'}]});
});

test('owner saves preserve optional wire headers and version and cover checklist CRUD', () => {
  const checklist = eventPath + '/{eventId}/checklist-items';
  for (const route of [eventPath, eventPath + '/{eventId}/schedules', eventPath + '/{eventId}/timelines', checklist]) {
    const post = owner.paths[route].post;
    const key = post.parameters.find(({name}) => name === 'Idempotency-Key');
    assert.equal(key.required, false);
    assert.equal(post.responses[200].content[json].schema.$ref, post.responses[201].content[json].schema.$ref);
    assert.equal(post.responses[409].content[json].schema.$ref, schemaRef('IdempotencyConflict'));
  }
  const detail = owner.paths[eventPath + '/{id}'];
  for (const operation of [detail.get, detail.put]) {
    assert.equal(operation.responses[200].content[json].schema.$ref, schemaRef('Event'));
  }
  assert.equal(detail.put.responses[409].content[json].schema.$ref, schemaRef('VersionConflict'));
  valid(checkOwner('UpdateEvent'), {title: 'Updated event'});
  valid(checkOwner('UpdateEvent'), {expectedVersion: 0});
  invalid(checkOwner('UpdateEvent'), {expectedVersion: -1});
  const id = fixture('queued').id;
  valid(checkOwner('Event'), {id, version: 0});
  invalid(checkOwner('Event'), {id});
  invalid(checkOwner('Event'), {id, version: -1});
  const checklistItem = {id, eventId: id, title: 'Materials', note: null, dueDate: null,
    completed: false, sortOrder: 0, createdAt: '2026-11-29T08:00:00Z', updatedAt: '2026-11-29T08:00:00Z'};
  valid(checkOwner('ChecklistItem'), checklistItem);
  valid(checkOwner('CreateChecklistItem'), {title: 'Materials'});
  invalid(checkOwner('CreateChecklistItem'), {title: 'Materials', completed: true});
  valid(checkOwner('UpdateChecklistItem'), {completed: true, dueDate: null});
  invalid(checkOwner('UpdateChecklistItem'), {assigneeSuggestion: 'Facilitator'});
  assert.equal(owner.paths[checklist].get.responses[200].content[json].schema.items.$ref, schemaRef('ChecklistItem'));
  assert.equal(owner.paths[checklist + '/{id}'].put.responses[200].content[json].schema.$ref, schemaRef('ChecklistItem'));
  assert.ok(owner.paths[checklist + '/{id}'].delete.responses[204]);
});

test('COPILOT_CONTEXT requires actingUserRef and uses the owner decision rules', () => {
  const check = checkAccess('EventAccessDecisionRequest');
  const request = {eventId: fixture('queued').id, action: 'COPILOT_CONTEXT'};
  valid(check, {...request, actingUserRef: 'organizer'});
  invalid(check, request);
  const response = checkAccess('EventAccessDecisionResponse');
  const allowed = {...read('event-access-decision-allow.example.json'), action: 'COPILOT_CONTEXT'};
  valid(response, allowed);
  invalid(response, {...allowed, ownerRef: null});
  const denied = {...read('event-access-decision-deny.example.json'), action: 'COPILOT_CONTEXT'};
  valid(response, denied);
  invalid(response, {...denied, ownerRef: 'organizer'});
});

test('Postman Copilot folder covers the contract using a bearer variable', () => {
  const collection = read('../../postman/Prestige-Planner.postman_collection.json');
  const folders = collection.item.filter(({name}) => name === 'Copilot');
  assert.equal(folders.length, 1);
  const pathVars = {backgroundId: '{{copilot_background_id}}', id: '{{copilot_generation_id}}', imageId: '{{copilot_image_id}}'};
  const expected = Object.entries(copilot.paths).flatMap(([route, methods]) =>
    Object.keys(methods).map((method) => method.toUpperCase() + ' {{gateway_service_url}}' +
      route.replace(/\{(\w+)\}/g, (_, name) => pathVars[name])));
  const actual = folders[0].item.map(({request}) => {
    assert.equal(request.auth.type, 'bearer');
    assert.equal(request.auth.bearer.find(({key}) => key === 'token').value, '{{access_token}}');
    if (request.method === 'POST' && !request.url.raw.endsWith('/preview')) {
      assert.equal(request.header.find(({key}) => key === 'Idempotency-Key').value, '{{Idempotency-Key}}');
    }
    return request.method + ' ' + request.url.raw;
  });
  assert.deepEqual(actual.sort(), expected.sort());
});
