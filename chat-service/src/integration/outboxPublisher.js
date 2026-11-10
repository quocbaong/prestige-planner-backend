const { Kafka, logLevel } = require('kafkajs');
const { database } = require('../config/dependencies');
const { log } = require('../observability/logger');

let stopped = true;
let timer;
let task;
let producer;
let connected = false;

async function publishPending({ runOnce = false, producer: suppliedProducer } = {}) {
  const activeProducer = suppliedProducer || producer;
  if (!activeProducer) throw new Error('Outbox producer is not configured');
  if (suppliedProducer) await activeProducer.connect();
  else if (!connected) { await activeProducer.connect(); connected = true; }
  while (!stopped || runOnce) {
    const client = await database.connect();
    let found;
    let sendError;
    try {
      await client.query('BEGIN');
      const result = await client.query(`SELECT id, aggregate_id, payload FROM outbox_events
        WHERE status='PENDING' AND event_type IN ('VendorChatMetricsUpdated', 'MessageReceived')
        ORDER BY created_at,id FOR UPDATE SKIP LOCKED LIMIT 1`);
      found = result.rowCount > 0;
      if (found) {
        const row = result.rows[0];
        try {
          await activeProducer.send({ topic: process.env.CHAT_EVENTS_TOPIC || 'prestige-planner.chat.events.v1',
            messages: [{ key: row.aggregate_id, value: JSON.stringify(row.payload) }] });
        } catch (error) { sendError = error; }
        if (sendError) await client.query("UPDATE outbox_events SET retry_count=retry_count+1 WHERE id=$1", [row.id]);
        else await client.query("UPDATE outbox_events SET status='PUBLISHED' WHERE id=$1", [row.id]);
      }
      await client.query('COMMIT');
    } catch (error) { await client.query('ROLLBACK'); if (!suppliedProducer) connected = false; throw error; }
    finally { client.release(); }
    if (sendError) { if (!suppliedProducer) connected = false; throw sendError; }
    if (!found) break;
  }
}
function schedule() {
  if (stopped) return;
  task = publishPending().catch(error => log('error', 'outbox.publish.failed', { error: error.message }))
    .finally(() => { if (!stopped) timer = setTimeout(schedule, 2000); });
}
function startOutboxPublisher() {
  stopped = false;
  const brokers = (process.env.KAFKA_BROKERS || 'localhost:9092').split(',').map(value => value.trim()).filter(Boolean);
  producer = new Kafka({ clientId: 'chat-service-outbox', brokers, logLevel: logLevel.ERROR }).producer({ allowAutoTopicCreation: false });
  schedule();
}
async function stopOutboxPublisher() {
  stopped = true;
  clearTimeout(timer);
  if (task) await task;
  if (producer) await producer.disconnect();
  producer = undefined; connected = false;
}
module.exports = { startOutboxPublisher, stopOutboxPublisher, publishPending };
