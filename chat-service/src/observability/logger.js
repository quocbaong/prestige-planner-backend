const { logLevel, serviceName } = require('../config/environment');

function log(level, event, fields = {}) {
  const entry = {
    timestamp: new Date().toISOString(),
    level,
    service: serviceName,
    event,
    ...fields
  };

  if (logLevel !== 'silent') {
    console.log(JSON.stringify(entry));
  }
}

module.exports = { log };
