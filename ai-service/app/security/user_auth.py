"""Public access-token authentication."""
from dataclasses import dataclass
from typing import Annotated

from fastapi import Depends, Request

from app.config import Settings
from app.security.jwks import JwksCache, authentication_required, get_jwks


@dataclass(frozen=True)
class Principal:
    userId: str
    role: str | None


def bearer(request: Request) -> str:
    parts = request.headers.get("Authorization", "").split()
    if len(parts) != 2 or parts[0].lower() != "bearer":
        raise authentication_required()
    return parts[1]


async def require_user(
    request: Request, jwks: Annotated[JwksCache, Depends(get_jwks)]
) -> Principal:
    claims = await jwks.verify(bearer(request), Settings.from_environment().auth_issuer)
    user_id, role = claims.get("userId"), claims.get("role")
    if (claims.get("typ") != "access" or not isinstance(user_id, str) or not user_id
            or (role is not None and not isinstance(role, str))):
        raise authentication_required()
    return Principal(user_id, role)
