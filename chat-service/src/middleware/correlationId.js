const { randomUUID } = require('node:crypto');

const HEADER_NAME = 'X-Correlation-Id';
const MAX_LENGTH = 128;

function correlationIdMiddleware(req, res, next) {
  const incoming = req.get(HEADER_NAME);
  const correlationId = incoming && incoming.length <= MAX_LENGTH
    ? incoming
    : randomUUID();

  req.correlationId = correlationId;
  res.setHeader(HEADER_NAME, correlationId);
  next();
}

module.exports = { correlationIdMiddleware, HEADER_NAME };
