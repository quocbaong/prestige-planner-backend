const http = require('node:http');

const app = require('./app');
const { port } = require('./config/environment');
const { log } = require('./observability/logger');
const { closeDependencies } = require('./config/dependencies');

const server = http.createServer(app);
let shuttingDown = false;

function startServer() {
  return new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, () => {
      server.removeListener('error', reject);
      log('info', 'service.started', { port });
      resolve(server);
    });
  });
}

function shutdown(signal) {
  if (shuttingDown) return;
  shuttingDown = true;
  log('info', 'service.shutdown.started', { signal });

  server.close(async error => {
    if (error) {
      log('error', 'service.shutdown.failed', { error: error.message });
      process.exitCode = 1;
      return;
    }
    await closeDependencies();
    log('info', 'service.shutdown.completed');
  });
}

if (require.main === module) {
  startServer().catch(error => {
    log('error', 'service.start.failed', { error: error.message });
    process.exitCode = 1;
  });
  process.on('SIGTERM', () => shutdown('SIGTERM'));
  process.on('SIGINT', () => shutdown('SIGINT'));
}

module.exports = { server, startServer, shutdown };
