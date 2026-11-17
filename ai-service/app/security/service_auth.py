"""Service identity authentication for internal endpoints."""
from collections.abc import Collection
from typing import Annotated

from fastapi import Depends, Request

from app.config import Settings
from app.core.errors import AiError
from app.security.jwks import JwksCache, authentication_required, get_jwks
from app.security.user_auth import bearer


def require_service(allowed_subjects: Collection[str] = ("chat-service",)):
    allowed = frozenset(allowed_subjects)

    async def dependency(request: Request, jwks: Annotated[JwksCache, Depends(get_jwks)]) -> dict:
        settings = Settings.from_environment()
        claims = await jwks.verify(bearer(request), settings.auth_issuer,
                                   settings.ai_service_audience)
        subject = claims.get("sub")
        if claims.get("typ") != "service" or not isinstance(subject, str) or not subject:
            raise authentication_required()
        if subject not in allowed:
            raise AiError("AI_FEATURE_FORBIDDEN", 403, "Forbidden")
        return claims

    return dependency
