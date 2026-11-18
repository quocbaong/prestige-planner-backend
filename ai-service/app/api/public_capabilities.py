"""Authenticated capability discovery."""
from typing import Annotated

from fastapi import APIRouter, Depends, Request

from app.api.health import dependency_status, provider_configured
from app.security.user_auth import Principal, require_user

router = APIRouter(prefix="/api/v1/ai")


@router.get("/capabilities")
def capabilities(request: Request, principal: Annotated[Principal, Depends(require_user)]):
    settings = request.app.state.settings
    reason = None
    if not settings.ai_enabled or not settings.ai_chat_enabled:
        reason = "FEATURE_DISABLED"
    elif not provider_configured(settings):
        reason = "AI_PROVIDER_UNAVAILABLE"
    elif not (settings.chat_internal_url.strip() and settings.auth_internal_url.strip()
              and settings.service_client_secret_ai_service.reveal().strip()):
        reason = "AI_PROVIDER_UNAVAILABLE"
    else:
        ready, worker = dependency_status(settings)
        if not ready or not worker:
            reason = "AI_PROVIDER_UNAVAILABLE"
    features = {name: {"enabled": False, "reasonCode": "FEATURE_DISABLED"} for name in (
        "aiChat", "rag", "personalTools", "copilot", "knowledge", "recommendations",
        "sentiment", "forecasting", "pricing", "handover", "aiAssistedReply",
    )}
    features["aiChat"] = {"enabled": reason is None, "reasonCode": reason}
    return {"schemaVersion": 1, "features": features, "limits": {
        "messageMaxChars": 4000, "briefMaxChars": 8000,
        "maxActiveRunsPerUser": settings.ai_quota_concurrent_per_user,
        "pollingInitialMs": 2000, "pollingMaxMs": 10000,
    }}
