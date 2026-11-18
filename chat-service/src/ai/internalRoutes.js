const express = require('express');
const { requireServiceJwt } = require('../middleware/serviceAuth');
const { getContext } = require('./context');
const { handleEvent } = require('./results');

function createInternalRouter({ database, checkAccess, emit }) {
  const router = express.Router();
  router.post('/ai-context', requireServiceJwt({ audience: 'chat-service', allowedSubjects: ['ai-service'] }),
    (req, res, next) => {
      if (typeof req.auth.scope !== 'string' || !req.auth.scope.split(' ').includes('ai:context:read')) {
        return res.status(403).json({ code: 'FORBIDDEN', message: 'Service access denied', correlationId: req.correlationId, details: [] });
      }
      return Promise.resolve(getContext(database, checkAccess, req.body)).then(result => res.json(result)).catch(next);
    });
  for (const kind of ['progress', 'results']) router.post(`/ai-${kind}`,
    requireServiceJwt({ audience: 'chat-service', allowedSubjects: ['ai-service'] }),
    (req, res, next) => Promise.resolve(handleEvent({ database, checkAccess, emit }, kind, req.body, req.get('Idempotency-Key')))
      .then(result => res.json(result)).catch(next));
  return router;
}
module.exports = { createInternalRouter };
