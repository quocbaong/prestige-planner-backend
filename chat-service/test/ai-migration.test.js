const test = require('node:test');
const assert = require('node:assert/strict');
const migration = require('../migrations/1700000000007_ai_chat');

function record(direction) {
  const statements = [];
  migration[direction]({ sql: sql => statements.push(sql) });
  return statements.join('\n').replace(/--[^\n]*/g, '').replace(/\s+/g, ' ').trim();
}

test('AI chat migration expands the existing schema and preserves human data', () => {
  const sql = record('up');
  assert.doesNotMatch(sql, /\b(?:DROP\s+(?:TABLE|COLUMN|INDEX|CONSTRAINT)|DELETE|TRUNCATE)\b/i);
  assert.match(sql, /UPDATE conversations SET type = 'HUMAN_CHAT' WHERE type IS NULL/i);
  assert.equal((sql.match(/\bUPDATE\b/gi) || []).length, 1);
  assert.match(sql, /ALTER COLUMN organizer_id DROP NOT NULL/i);
  assert.match(sql, /ALTER COLUMN pair_key DROP NOT NULL/i);
  assert.match(sql, /type <> 'HUMAN_CHAT' OR \(organizer_id IS NOT NULL AND pair_key IS NOT NULL\)/i);
  assert.match(sql, /type <> 'AI_CHAT' OR \(ai_owner_id IS NOT NULL AND ai_lifecycle IS NOT NULL\)/i);
  assert.match(sql, /ai_lifecycle VARCHAR\(16\) CHECK \(ai_lifecycle IN \('OPEN', 'ARCHIVED'\)\)/i);
  assert.match(sql, /version INTEGER NOT NULL DEFAULT 1/i);
  assert.match(sql, /accepted_answer_turn_id UUID UNIQUE/i);
  assert.match(sql, /UNIQUE \(conversation_id, source_message_id\)/i);
  assert.match(sql, /CREATE UNIQUE INDEX \w+ ON ai_turns \(conversation_id\) WHERE status IN \('QUEUED', 'RUNNING'\)/i);
  assert.match(sql, /UNIQUE \(turn_id, attempt\)/i);
  assert.match(sql, /UNIQUE \(kind, idempotency_key\)/i);
  assert.match(sql, /UNIQUE \(actor, operation, key\)/i);
  assert.match(sql, /expires_at >= created_at \+ INTERVAL '7 days'/i);
  for (const table of ['ai_turns', 'ai_run_projections', 'ai_dispatch_outbox', 'ai_inbound_events', 'chat_idempotency_keys']) {
    assert.match(sql, new RegExp(`CREATE TABLE ${table} \\(`, 'i'));
  }
  assert.doesNotMatch(sql, /(?:ALTER|INSERT INTO|CREATE TABLE) outbox_events\b/i);
});

test('rollback is guarded before removing AI schema', () => {
  const sql = record('down');
  assert.match(sql, /LOCK TABLE conversations IN ACCESS EXCLUSIVE MODE/i);
  assert.match(sql, /IF EXISTS \(SELECT 1 FROM conversations WHERE type = 'AI_CHAT'\) THEN RAISE EXCEPTION/i);
  assert.ok(sql.indexOf('RAISE EXCEPTION') < sql.indexOf('DROP TABLE'));
  assert.doesNotMatch(sql, /\b(?:DELETE|TRUNCATE|UPDATE)\b/i);
});

test('dispatch marker migration is additive and reversible', () => {
  const marker = require('../migrations/1700000000008_ai_dispatched_at');
  const statements = [];
  marker.up({ sql: sql => statements.push(sql) });
  assert.match(statements[0], /^ALTER TABLE ai_run_projections ADD COLUMN dispatched_at TIMESTAMPTZ$/);
  marker.down({ sql: sql => statements.push(sql) });
  assert.match(statements[1], /^ALTER TABLE ai_run_projections DROP COLUMN dispatched_at$/);
});
