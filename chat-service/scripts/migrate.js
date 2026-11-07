const path = require('node:path');
const { runner } = require('node-pg-migrate');
const { database } = require('../src/config/environment');

runner({
  databaseUrl: database,
  dir: path.join(__dirname, '..', 'migrations'),
  direction: 'up',
  migrationsTable: 'pgmigrations',
  count: Infinity
}).catch(error => {
  console.error('Chat database migration failed:', error.message);
  process.exitCode = 1;
});
