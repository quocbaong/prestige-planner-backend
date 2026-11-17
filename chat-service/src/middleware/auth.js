const { createRemoteJWKSet, jwtVerify, errors } = require('jose');
const { jwksUri, issuer } = require('../config/environment');
const jwks = createRemoteJWKSet(new URL(jwksUri));
async function verifySignedToken(token, options = {}) {
  const { payload } = await jwtVerify(token, jwks, { issuer, requiredClaims: ['exp'], ...options });
  return payload;
}

async function verifyToken(token) {
  const payload = await verifySignedToken(token);
  if (payload.typ !== 'access') throw new errors.JWTInvalid('Invalid token type');
  return payload;
}

async function authenticate(req, res, next) {
  const authorization = req.get('Authorization') || '';
  if (!authorization.startsWith('Bearer ') || !authorization.slice(7).trim()) {
    return res.status(401).json({ code: 'AUTHENTICATION_REQUIRED', message: 'Authentication required', correlationId: req.correlationId, details: [] });
  }
  try {
    const payload = await verifyToken(authorization.slice(7));
    req.auth = payload;
    return next();
  } catch (error) {
    const rejected = error instanceof errors.JWTInvalid || error instanceof errors.JWTClaimValidationFailed ||
      error instanceof errors.JWTExpired || error instanceof errors.JWSInvalid ||
      error instanceof errors.JWSSignatureVerificationFailed || error instanceof errors.JWKSNoMatchingKey ||
      error instanceof errors.JOSEAlgNotAllowed;
    return res.status(rejected ? 401 : 503).json({
      code: rejected ? 'AUTHENTICATION_REQUIRED' : 'AUTH_UNAVAILABLE',
      message: rejected ? 'Invalid bearer token' : 'Authentication service unavailable',
      correlationId: req.correlationId, details: []
    });
  }
}

module.exports = { authenticate, verifyToken, verifySignedToken };
