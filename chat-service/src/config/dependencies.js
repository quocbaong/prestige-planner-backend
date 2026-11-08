const { Pool } = require('pg');
const Redis = require('ioredis');
const environment = require('./environment');
const { log } = require('../observability/logger');

const database = new Pool(environment.database);
database.on('error', error => log('error', 'database.pool.error', { error: error.message }));
const redis = new Redis(environment.redis);
redis.on('error', error => log('error', 'redis.connection.error', { error: error.message }));

async function readiness() {
  const checks = await Promise.allSettled([
    database.query('SELECT 1'),
    (async () => {
      if (redis.status === 'wait' || redis.status === 'end') await redis.connect();
      const result = await redis.ping();
      if (result !== 'PONG') throw new Error('Redis ping failed');
    })()
  ]);
  const components = {
    database: { status: checks[0].status === 'fulfilled' ? 'UP' : 'DOWN' },
    redis: { status: checks[1].status === 'fulfilled' ? 'UP' : 'DOWN' }
  };
  const events = require('../integration/orderEvents');
  if (events.orderEventsEnabled()) components.orderEvents = { status: events.orderEventsReady() ? 'UP' : 'DOWN' };
  return { status: Object.values(components).every(check => check.status === 'UP') ? 'UP' : 'DOWN', components };
}

async function closeDependencies() {
  await database.end();
  redis.disconnect();
}

module.exports = { database, readiness, closeDependencies };
