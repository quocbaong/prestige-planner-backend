const nodeEnvironment = process.env.NODE_ENV || 'development';
const port = Number.parseInt(process.env.PORT || '8089', 10);

if (!Number.isInteger(port) || port < 1 || port > 65535) {
  throw new Error('PORT must be an integer between 1 and 65535');
}

module.exports = {
  nodeEnvironment,
  port,
  logLevel: process.env.LOG_LEVEL || 'info',
  serviceName: 'chat-service'
};
