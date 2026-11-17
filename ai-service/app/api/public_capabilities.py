"""Authenticated capability discovery."""
from typing import Annotated

from fastapi import APIRouter, Depends, Request

from app.api.health import dependency_status, provider_configured
from app.security.user_auth import Principal, require_user

router = APIRouter(prefix="/api/v1/ai")


@router.get("/capabilities")
def capabilities(request: Request, principal: Annotated[Principal, Depends(require_user)]):
    settings = request.app.state.settings
    enabled = False
    if settings.ai_enabled and settings.ai_chat_enabled and provider_configured(settings):
        ready, worker = dependency_status(settings)
        # P1 has no context source, so chat remains disabled even with a live worker.
        context_source_ready = False
        enabled = ready and worker and context_source_ready
    features = {name: {"enabled": False, "reasonCode": "FEATURE_DISABLED"} for name in (
        "aiChat", "rag", "personalTools", "copilot", "knowledge", "recommendations",
        "sentiment", "forecasting", "pricing", "handover", "aiAssistedReply",
    )}
    if enabled:
        features["aiChat"] = {"enabled": True, "reasonCode": None}
    return {"schemaVersion": 1, "features": features, "limits": {
        "messageMaxChars": 4000, "briefMaxChars": 8000,
        "maxActiveRunsPerUser": settings.ai_quota_concurrent_per_user,
        "pollingInitialMs": 2000, "pollingMaxMs": 10000,
    }}
