/* Run only against a local Gateway and dedicated test accounts. */
const { randomUUID } = require('node:crypto');
const { io } = require('socket.io-client');

const required = ['AI_E2E_BASE_URL', 'AI_E2E_A_EMAIL', 'AI_E2E_A_PASSWORD', 'AI_E2E_B_EMAIL', 'AI_E2E_B_PASSWORD'];
const missing = required.filter(name => !process.env[name]);
if (missing.length) throw new Error(`Missing runtime variables: ${missing.join(', ')}`);
const base = new URL(process.env.AI_E2E_BASE_URL);
if (!['http:', 'https:'].includes(base.protocol) || base.username || base.password || base.pathname !== '/' || base.search || base.hash) {
  throw new Error('AI_E2E_BASE_URL must be a Gateway origin without credentials or path');
}
const origin = base.origin;
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
function check(condition, label) { if (!condition) throw new Error(label); }

async function request(path, { token, method = 'GET', body, key } = {}) {
  const response = await fetch(origin + path, {
    method, redirect: 'manual', signal: AbortSignal.timeout(15000),
    headers: { ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(body ? { 'Content-Type': 'application/json' } : {}), ...(key ? { 'Idempotency-Key': key } : {}) },
    ...(body ? { body: JSON.stringify(body) } : {})
  });
  let data = {};
  try { data = await response.json(); } catch (_) { /* Non-JSON responses still have a status. */ }
  return { status: response.status, data };
}
async function login(email, password) {
  const result = await request('/api/v1/auth/login', { method: 'POST', body: { email, password } });
  check(result.status === 200 && typeof result.data.accessToken === 'string', `Login failed (HTTP ${result.status})`);
  return result.data.accessToken;
}
async function main() {
  const a = await login(process.env.AI_E2E_A_EMAIL, process.env.AI_E2E_A_PASSWORD);
  const b = await login(process.env.AI_E2E_B_EMAIL, process.env.AI_E2E_B_PASSWORD);
  const capabilities = await request('/api/v1/ai/capabilities', { token: a });
  check(capabilities.status === 200 && capabilities.data.features?.aiChat?.enabled === true, 'AI chat capability unavailable');
  console.log('capabilities: aiChat enabled');
  const socket = io(origin, { path: '/api/v1/chat/socket', transports: ['websocket'], auth: { token: a }, reconnection: false });
  let succeeded = false;
  let socketSucceeded = false;
  const assistantIds = new Set();
  let conversationId;
  let runId;
  socket.on('ai:status', event => {
    if (event.conversationId === conversationId && event.runId === runId && event.status === 'SUCCEEDED') {
      socketSucceeded = true;
      succeeded = true;
    }
  });
  socket.on('message:new', event => {
    const message = event?.message;
    if (message?.conversation_id === conversationId && message.sender_role === 'AI_ASSISTANT') assistantIds.add(message.id);
  });
  try {
    await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('Socket connection timeout')), 10000);
      socket.once('connect', () => { clearTimeout(timer); resolve(); });
      socket.once('connect_error', () => { clearTimeout(timer); reject(new Error('Socket connection failed')); });
    });
    const created = await request('/api/v1/chat/ai/conversations', { token: a, method: 'POST', body: {}, key: randomUUID() });
    check(created.status === 201 && created.data.id, `AI conversation creation failed (HTTP ${created.status})`);
    conversationId = created.data.id;
    const path = `/api/v1/chat/conversations/${encodeURIComponent(conversationId)}/messages`;
    const input = { clientMessageId: randomUUID(), kind: 'TEXT', body: 'What can you help me with?' };
    const sent = await request(path, { token: a, method: 'POST', body: input });
    check(sent.status === 201 && sent.data.message?.id && sent.data.aiRun?.id, `AI send failed (HTTP ${sent.status})`);
    runId = sent.data.aiRun.id;
    console.log(`conversationId=${conversationId} messageId=${sent.data.message.id} runId=${runId} status=${sent.data.aiRun.status}`);
    const active = await request(path, { token: a, method: 'POST', body: { ...input, clientMessageId: randomUUID() } });
    check(active.status === 409 && active.data.code === 'AI_TURN_IN_PROGRESS', `Active-turn check failed or run finished too quickly (HTTP ${active.status})`);
    console.log('active turn: 409 AI_TURN_IN_PROGRESS');
    const deadline = Date.now() + 120000;
    while (Date.now() < deadline && !(succeeded && assistantIds.size)) {
      await sleep(2000);
      if (succeeded && assistantIds.size) break;
      const run = await request(`/api/v1/chat/conversations/${encodeURIComponent(conversationId)}/ai-runs/${encodeURIComponent(runId)}`, { token: a });
      check(run.status === 200, `Run poll failed (HTTP ${run.status})`);
      if (['FAILED', 'CANCELLED', 'EXPIRED'].includes(run.data.status)) throw new Error(`Run ended ${run.data.status}`);
      if (run.data.status === 'SUCCEEDED') { succeeded = true; break; }
    }
    check(succeeded, 'Run did not succeed before timeout');
    const history = await request(path, { token: a });
    check(history.status === 200 && Array.isArray(history.data.messages) && !history.data.hasMore, 'Complete history unavailable');
    const assistants = history.data.messages.filter(message => message.sender_role === 'AI_ASSISTANT');
    check(assistants.length === 1, `Expected one assistant message, found ${assistants.length}`);
    console.log(`run status=SUCCEEDED assistantMessageId=${assistants[0].id} answerLength=${[...(assistants[0].body || '')].length} socketStatus=${socketSucceeded} socketMessage=${assistantIds.has(assistants[0].id)} (poll fallback permitted)`);
    const replay = await request(path, { token: a, method: 'POST', body: input });
    check(replay.status === 200 && replay.data.message?.id === sent.data.message.id && replay.data.aiRun?.id === runId, 'Replay did not return the same IDs');
    const conflict = await request(path, { token: a, method: 'POST', body: { ...input, body: `${input.body} Changed.` } });
    check(conflict.status === 409 && conflict.data.code === 'IDEMPOTENCY_CONFLICT', 'Different-body replay did not conflict');
    console.log('replay: 200 same IDs; different body: 409 IDEMPOTENCY_CONFLICT');
    const other = await request(path, { token: b });
    check([403, 404].includes(other.status), `Cross-account read was not denied (HTTP ${other.status})`);
    const internal = await request('/internal/v1/ai-context', { token: a });
    check([403, 404].includes(internal.status), `Gateway internal path was not blocked (HTTP ${internal.status})`);
    console.log(`isolation: HTTP ${other.status}; internal route: HTTP ${internal.status}`);
    const humans = await request('/api/v1/chat/conversations?type=HUMAN_CHAT', { token: a });
    check(humans.status === 200 && humans.data.conversations?.length, 'No existing human conversation available for regression');
    const humanId = humans.data.conversations[0].id;
    const human = await request(`/api/v1/chat/conversations/${encodeURIComponent(humanId)}/messages`, {
      token: a, method: 'POST', body: { clientMessageId: randomUUID(), kind: 'TEXT', body: 'Local integration verification.' }
    });
    check(human.status === 201 && human.data.message?.id, `Human send failed (HTTP ${human.status})`);
    console.log(`human conversationId=${humanId} messageId=${human.data.message.id} status=201`);
    console.log('PASS: AI chat Gateway checks');
  } finally { socket.disconnect(); }
}
main().catch(error => { console.error(`FAIL: ${error.message}`); process.exitCode = 1; });
