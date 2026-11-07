const nodeEnvironment = process.env.NODE_ENV || 'development';
const port = Number.parseInt(process.env.PORT || '8089', 10);

if (!Number.isInteger(port) || port < 1 || port > 65535) {
  throw new Error('PORT must be an integer between 1 and 65535');
}

module.exports = {
  nodeEnvironment,
  port,
  logLevel: process.env.LOG_LEVEL || 'info',
  serviceName: 'chat-service',
  database: {
    host: process.env.CHAT_DB_HOST || 'localhost',
    port: Number(process.env.CHAT_DB_PORT || 55432),
    database: process.env.CHAT_DB_NAME || 'chat_db',
    user: process.env.CHAT_DB_USER || 'chat_owner',
    password: process.env.CHAT_DB_PASSWORD || 'local-chat-only',
    connectionTimeoutMillis: 3000
  },
  redis: {
    host: process.env.REDIS_HOST || 'localhost',
    port: Number(process.env.REDIS_PORT || 6379),
    password: process.env.REDIS_PASSWORD || 'local-redis-only',
    lazyConnect: true,
    connectTimeout: 3000,
    maxRetriesPerRequest: 1,
    enableOfflineQueue: false
  },
  jwksUri: process.env.AUTH_JWKS_URI || 'http://localhost:8081/.well-known/jwks.json',
  issuer: process.env.AUTH_ISSUER || 'http://localhost:8081'
};
