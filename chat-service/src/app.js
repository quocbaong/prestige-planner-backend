const express = require('express');

const { router: healthRoutes, healthResponse } = require('./routes/healthRoutes');
const { authenticate } = require('./middleware/auth');
const { readiness } = require('./config/dependencies');
const { correlationIdMiddleware } = require('./middleware/correlationId');
const { requestLogger } = require('./middleware/requestLogger');
const { router: conversationRoutes } = require('./routes/conversationRoutes');
const { createRouter: createAiConversations } = require('./ai/aiConversations');
const { database } = require('./config/dependencies');
const environment = require('./config/environment');
const { verifyEvent } = require('./integration/attendeeContextClient');
const { emitConversation, emitToUser } = require('./realtime/realtime');
const { createRealtimePublishRouter } = require('./realtime/publishRoutes');
const { createInternalRouter } = require('./ai/internalRoutes');
const { accountAccessResult } = require('./integration/authAccessClient');

const app = express();

app.disable('x-powered-by');
app.use(correlationIdMiddleware);
app.use(requestLogger);
app.use(express.json({ limit: '100kb' }));
app.use('/actuator/health', healthRoutes);
app.use('/internal/v1', createInternalRouter({ database, checkAccess: accountAccessResult }));
app.use('/internal/v1', createRealtimePublishRouter({ emitToUser }));
app.use('/api/v1/chat', authenticate);
app.get('/api/v1/chat/health', healthResponse);
app.get('/api/v1/chat/ready', async (_req, res) => {
  const result = await readiness();
  res.status(result.status === 'UP' ? 200 : 503).json(result);
});
app.use('/api/v1/chat', createAiConversations({ database, verifyEvent, enabled: () => environment.aiChatEnabled,
  emitUpdate: (id, conversation) => emitConversation(id, 'conversation:updated', { conversation }) }));
app.use('/api/v1/chat', require('./ai/handover').createRouter({ database }));
app.use('/api/v1/chat', conversationRoutes);
app.get('/actuator/prometheus', (_req, res) => {
  res.type('text/plain').send('# HELP chat_service_up Chat Service process health\n# TYPE chat_service_up gauge\nchat_service_up 1\n');
});

app.use((req, res) => {
  res.status(404).json({
    code: 'ROUTE_NOT_FOUND',
    message: 'No business endpoint is public in the optional services Chat skeleton',
    correlationId: req.correlationId,
    details: []
  });
});

app.use((error, req, res, _next) => {
  const status = error.status === 503 && (error.aiError || ['MARKETPLACE_UNAVAILABLE', 'EVENT_UNAVAILABLE', 'ORDER_UNAVAILABLE'].includes(error.code)) ? 503 :
    Number.isInteger(error.status) && error.status >= 400 && error.status < 500 ? error.status : 500;
  const code = error.code && status !== 500 ? error.code : status === 400 ? 'INVALID_REQUEST' : status === 413 ? 'PAYLOAD_TOO_LARGE' : 'INTERNAL_ERROR';
  const message = status === 400 && !error.code ? 'Invalid request body' : status === 413 ? 'Request body is too large' : status === 500 ? 'Internal server error' : error.message;
  res.status(status).json({ code, message, correlationId: req.correlationId, details: [] });
});

module.exports = app;
