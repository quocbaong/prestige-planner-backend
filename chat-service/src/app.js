const express = require('express');

const healthRoutes = require('./routes/healthRoutes');
const { correlationIdMiddleware } = require('./middleware/correlationId');
const { requestLogger } = require('./middleware/requestLogger');

const app = express();

app.disable('x-powered-by');
app.use(express.json({ limit: '100kb' }));
app.use(correlationIdMiddleware);
app.use(requestLogger);
app.use('/actuator/health', healthRoutes);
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

module.exports = app;
