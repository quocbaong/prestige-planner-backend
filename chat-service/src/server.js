const http = require('node:http');

const app = require('./app');
const { port, aiChatEnabled } = require('./config/environment');
const { log } = require('./observability/logger');
const { closeDependencies } = require('./config/dependencies');
const { startRealtime, stopRealtime } = require('./realtime/realtime');
const { startOrderEvents, stopOrderEvents } = require('./integration/orderEvents');
const { verifyVendorSlaSchema, startVendorSlaWorker, stopVendorSlaWorker } = require('./integration/vendorSlaWorker');
const { startOutboxPublisher, stopOutboxPublisher } = require('./integration/outboxPublisher');
const { startLifecycleWorker, stopLifecycleWorker } = require('./integration/lifecycleWorker');
const { startAiDispatcher, stopAiDispatcher } = require('./ai/dispatcher');
const { startAiReconciler, stopAiReconciler } = require('./ai/reconciler');

const server = http.createServer(app);
let shuttingDown = false;

async function startServer() {
  await verifyVendorSlaSchema();
  await startRealtime(server);
  await startOrderEvents();
  startVendorSlaWorker();
  startOutboxPublisher();
  startLifecycleWorker();
  if (aiChatEnabled) { startAiDispatcher(); startAiReconciler(); }
  return new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, () => {
      server.removeListener('error', reject);
      log('info', 'service.started', { port });
      resolve(server);
    });
  });
}

async function shutdown(signal) {
  if (shuttingDown) return;
  shuttingDown = true;
  log('info', 'service.shutdown.started', { signal });

  try {
    await stopAiReconciler();
    await stopAiDispatcher();
    await stopVendorSlaWorker();
    await stopLifecycleWorker();
    await stopOutboxPublisher();
    await stopOrderEvents();
    await stopRealtime();
    await closeDependencies();
    log('info', 'service.shutdown.completed');
  } catch (error) {
    log('error', 'service.shutdown.failed', { error: error.message });
    process.exitCode = 1;
  }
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
