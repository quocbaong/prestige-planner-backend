"""Bounded JWKS cache and shared JWT verification."""
import asyncio
import time
from functools import lru_cache

import httpx
import jwt

from app.config import Settings
from app.core.errors import AiError


def authentication_required():
    return AiError("AUTHENTICATION_REQUIRED", 401, "Authentication required")


def auth_unavailable():
    return AiError("AUTH_UNAVAILABLE", 503, "Authentication service unavailable")


class JwksCache:
    def __init__(self, uri, *, ttl=300, max_keys=32, timeout=3, transport=None):
        if ttl <= 0 or max_keys <= 0 or timeout <= 0:
            raise ValueError("Invalid JWKS cache configuration")
        self.uri, self.ttl, self.max_keys, self.timeout = uri, ttl, max_keys, timeout
        self.transport = transport
        self._keys = {}
        self._expires = 0.0
        self._lock = asyncio.Lock()

    async def _fetch(self):
        try:
            async with httpx.AsyncClient(transport=self.transport, timeout=self.timeout) as client:
                response = await client.get(self.uri)
                response.raise_for_status()
                data = response.json()
            keys = data["keys"]
            if not isinstance(keys, list) or len(keys) > self.max_keys:
                raise ValueError("Invalid JWKS")
            parsed = {}
            for item in keys:
                if not isinstance(item, dict):
                    raise ValueError("Invalid JWKS")
                kid = item.get("kid")
                if not isinstance(kid, str) or not kid or kid in parsed:
                    raise ValueError("Invalid JWKS")
                if item.get("kty") == "RSA" and item.get("use", "sig") == "sig":
                    parsed[kid] = jwt.PyJWK.from_dict(item, algorithm="RS256").key
            self._keys = parsed
            self._expires = time.monotonic() + self.ttl
        except (httpx.HTTPError, ValueError, KeyError, TypeError, jwt.PyJWTError):
            raise auth_unavailable() from None

    async def verify(self, token, issuer, audience=None):
        try:
            header = jwt.get_unverified_header(token)
            kid = header.get("kid")
            if header.get("alg") != "RS256" or not isinstance(kid, str) or not kid:
                raise jwt.InvalidTokenError()
            async with self._lock:
                if time.monotonic() >= self._expires or kid not in self._keys:
                    await self._fetch()
                key = self._keys.get(kid)
            if key is None or not issuer:
                raise jwt.InvalidTokenError()
            return jwt.decode(
                token, key, algorithms=["RS256"], issuer=issuer, audience=audience,
                options={"require": ["iss", "exp"], "verify_aud": audience is not None,
                         "strict_aud": audience is not None},
            )
        except (jwt.InvalidTokenError, ValueError, TypeError):
            raise authentication_required() from None


@lru_cache(maxsize=1)
def get_jwks():
    return JwksCache(Settings.from_environment().auth_jwks_uri)
