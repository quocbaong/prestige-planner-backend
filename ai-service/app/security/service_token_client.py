"""Client credentials tokens, kept in memory only."""
import asyncio
import time

import httpx

from app.config import Settings
from app.security.jwks import auth_unavailable


class ServiceTokenClient:
    def __init__(self, settings: Settings, *, transport=None, timeout=3, refresh_margin=30):
        self._settings = settings
        self._transport = transport
        self._timeout = timeout
        self._margin = refresh_margin
        self._cache = {}
        self._lock = asyncio.Lock()

    async def get_token(self, audience: str, scope: str | None = None) -> str:
        secret = self._settings.service_client_secret_ai_service.reveal()
        if not secret.strip() or not audience or not self._settings.auth_internal_url:
            raise auth_unavailable()
        async with self._lock:
            cached = self._cache.get((audience, scope))
            if cached and time.monotonic() < cached[1]:
                return cached[0]
            body = {"grant_type": "client_credentials", "client_id": "ai-service",
                    "client_secret": secret, "audience": audience}
            if scope is not None:
                body["scope"] = scope
            try:
                async with httpx.AsyncClient(
                    transport=self._transport, timeout=self._timeout
                ) as client:
                    response = await client.post(
                        self._settings.auth_internal_url.rstrip("/")
                        + "/api/v1/internal/service-tokens", json=body)
                    response.raise_for_status()
                    payload = response.json()
                token, expires = payload["access_token"], payload["expires_in"]
                if (not isinstance(token, str) or not token or isinstance(expires, bool)
                        or not isinstance(expires, int | float) or expires <= 0
                        or payload.get("token_type", "").lower() != "bearer"):
                    raise ValueError("Invalid response")
                self._cache[(audience, scope)] = (
                    token, time.monotonic() + max(0, expires - self._margin))
                return token
            except (httpx.HTTPError, ValueError, KeyError, TypeError, AttributeError):
                raise auth_unavailable() from None
