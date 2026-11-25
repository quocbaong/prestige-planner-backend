"""Short-lived delegated grants, held only in memory."""
from dataclasses import dataclass, field
from datetime import UTC, datetime
from urllib.parse import quote

import httpx
from pydantic import BaseModel, ConfigDict, Field

from app.config import Secret
from app.security.service_token_client import ServiceTokenClient


class AuthorizationRevoked(Exception):
    pass


class AuthorizationUnavailable(Exception):
    pass


class _GrantResponse(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    grantToken: str = Field(min_length=1)
    expiresAt: datetime


@dataclass(frozen=True)
class Grant:
    token: Secret = field(repr=False)
    expires_at: datetime

    def __repr__(self):
        return f"Grant(token=Secret('********'), expires_at={self.expires_at!r})"


class GrantClient:
    def __init__(self, settings, tokens=None, transport=None):
        self.settings = settings
        self.tokens = tokens or ServiceTokenClient(settings)
        self.transport = transport

    async def issue(self, authorization_ref, run_id, audience, scopes, deadline):
        try:
            if not self.settings.auth_internal_url or not authorization_ref or not run_id:
                raise ValueError
            if not isinstance(deadline, datetime) or deadline.utcoffset() is None:
                raise ValueError
            token = await self.tokens.get_token(
                self.settings.auth_service_audience, "auth:ai-grant:issue"
            )
            async with httpx.AsyncClient(transport=self.transport, timeout=3) as client:
                response = await client.post(
                    self.settings.auth_internal_url.rstrip("/")
                    + "/api/v1/internal/ai-authorizations/"
                    + quote(str(authorization_ref), safe="") + "/grants",
                    headers={"Authorization": f"Bearer {token}"},
                    json={"runId": str(run_id), "audience": audience, "scopes": list(scopes)},
                )
            if response.status_code in (403, 409):
                raise AuthorizationRevoked("Authorization revoked")
            if response.status_code != 200:
                raise ValueError
            result = _GrantResponse.model_validate_json(response.content)
            if (result.expiresAt.utcoffset() is None or result.expiresAt > deadline
                    or result.expiresAt <= datetime.now(UTC)):
                raise ValueError
            return Grant(Secret(result.grantToken), result.expiresAt)
        except AuthorizationRevoked:
            raise
        except Exception:
            raise AuthorizationUnavailable("Authorization unavailable") from None
