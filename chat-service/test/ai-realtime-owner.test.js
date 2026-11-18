const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const { createRequire } = require('node:module');

test('AI status is sent only to the current owner participant', async () => {
  const file = require.resolve('../src/realtime/realtime');
  const actualRequire = createRequire(file);
  let rows = [{ ai_owner_id: 'owner' }];
  const database = { query: async (sql, params) => {
    assert.match(sql, /p.user_id=c.ai_owner_id/);
    assert.match(sql, /p.left_at IS NULL/);
    assert.equal(params.length, 1); assert.equal(params[0], 'conversation');
    return { rows };
  } };
  const sandbox = { module: { exports: {} }, require: name => name === '../config/dependencies' ? { database } : actualRequire(name),
    setTimeout, clearTimeout, setInterval, clearInterval, process };
  vm.runInNewContext(`${fs.readFileSync(file, 'utf8')}\nmodule.exports.setIo = value => { io = value; };`, sandbox, { filename: file });
  const sent = [];
  sandbox.module.exports.setIo({ to: room => ({ emit: (event, payload) => sent.push({ room, event, payload }) }) });
  await sandbox.module.exports.emitToAiOwner('conversation', 'ai:status', { runId: 'run' });
  assert.equal(sent.length, 1); assert.equal(sent[0].room, 'user:owner');
  rows = [];
  await sandbox.module.exports.emitToAiOwner('conversation', 'ai:status', {});
  assert.equal(sent.length, 1);
});
