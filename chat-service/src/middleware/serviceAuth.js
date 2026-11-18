const { errors } = require('jose');
const { verifySignedToken } = require('./auth');

function requireServiceJwt({ audience, allowedSubjects }) {
  return async (req, res, next) => {
    const authorization = req.get('Authorization') || '';
    const deny = (status, code, message) => res.status(status).json({
      code, message, correlationId: req.correlationId, details: []
    });
    if (!authorization.startsWith('Bearer ') || !authorization.slice(7).trim()) {
      return deny(401, 'AUTHENTICATION_REQUIRED', 'Authentication required');
    }
    try {
      const payload = await verifySignedToken(authorization.slice(7), { audience });
      if (payload.aud !== audience || payload.typ !== 'service') return deny(401, 'AUTHENTICATION_REQUIRED', 'Invalid bearer token');
      if (!allowedSubjects.includes(payload.sub)) return deny(403, 'FORBIDDEN', 'Service access denied');
      req.auth = payload;
      return next();
    } catch (error) {
      const rejected = error instanceof errors.JOSEError;
      return deny(rejected ? 401 : 503, rejected ? 'AUTHENTICATION_REQUIRED' : 'AUTH_UNAVAILABLE',
        rejected ? 'Invalid bearer token' : 'Authentication service unavailable');
    }
  };
}

module.exports = { requireServiceJwt };
