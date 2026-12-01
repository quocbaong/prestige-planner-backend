"""Authenticated capability discovery."""
from typing import Annotated

from fastapi import APIRouter, Depends, Request

from app.api.health import dependency_status, provider_configured
from app.security.user_auth import Principal, require_user

router = APIRouter(prefix="/api/v1/ai")


@router.get("/capabilities")
def capabilities(request: Request, principal: Annotated[Principal, Depends(require_user)]):
    settings = request.app.state.settings
    ready, worker = dependency_status(settings)
    reason = None
    if not settings.ai_enabled or not settings.ai_chat_enabled:
        reason = "FEATURE_DISABLED"
    elif not provider_configured(settings):
        reason = "AI_PROVIDER_UNAVAILABLE"
    elif not (settings.chat_internal_url.strip() and settings.auth_internal_url.strip()
              and settings.service_client_secret_ai_service.reveal().strip()):
        reason = "AI_PROVIDER_UNAVAILABLE"
    else:
        if not ready or not worker:
            reason = "AI_PROVIDER_UNAVAILABLE"
    features = {name: {"enabled": False, "reasonCode": "FEATURE_DISABLED"} for name in (
        "aiChat", "rag", "personalTools", "copilot", "knowledge", "recommendations",
        "sentiment", "forecasting", "pricing", "handover", "aiAssistedReply",
    )}
    features["aiChat"] = {"enabled": reason is None, "reasonCode": reason}
    personal_reason = None
    if not (settings.ai_enabled and settings.ai_chat_enabled
            and settings.ai_personal_tools_enabled):
        personal_reason = "FEATURE_DISABLED"
    elif principal.role != "ATTENDEE":
        personal_reason = "ROLE_NOT_SUPPORTED"
    elif not all(value.strip() for value in (
        settings.order_internal_url, settings.ticket_internal_url, settings.event_internal_url,
        settings.auth_internal_url, settings.service_client_secret_ai_service.reveal(),
    )):
        personal_reason = "DEPENDENCY_UNAVAILABLE"
    features["personalTools"] = {
        "enabled": personal_reason is None, "reasonCode": personal_reason,
    }
    handover_reason = reason if reason is not None else (
        None if principal.role == "ATTENDEE" else "ROLE_NOT_SUPPORTED"
    )
    features["handover"] = {"enabled": handover_reason is None, "reasonCode": handover_reason}
    knowledge_reason = "FEATURE_DISABLED"
    if settings.ai_enabled and settings.ai_knowledge_enabled and principal.role in {
        "ADMIN", "ORGANIZER"
    }:
        knowledge_reason = None if ready else "AI_PROVIDER_UNAVAILABLE"
    features["knowledge"] = {
        "enabled": knowledge_reason is None, "reasonCode": knowledge_reason
    }
    copilot_reason = None
    if not (settings.ai_enabled and settings.ai_copilot_enabled):
        copilot_reason = "FEATURE_DISABLED"
    elif principal.role != "ORGANIZER":
        copilot_reason = "ROLE_NOT_SUPPORTED"
    elif not ready or not provider_configured(settings):
        copilot_reason = "AI_PROVIDER_UNAVAILABLE"
    features["copilot"] = {"enabled": copilot_reason is None, "reasonCode": copilot_reason}
    rag_reason = reason
    if not settings.ai_enabled or not settings.ai_chat_enabled or not settings.ai_rag_enabled:
        rag_reason = "FEATURE_DISABLED"
    elif reason is None and not settings.gemini_api_key.reveal().strip():
        rag_reason = "AI_PROVIDER_UNAVAILABLE"
    features["rag"] = {"enabled": rag_reason is None, "reasonCode": rag_reason}
    return {"schemaVersion": 1, "features": features, "limits": {
        "messageMaxChars": 4000, "briefMaxChars": 8000,
        "maxActiveRunsPerUser": settings.ai_quota_concurrent_per_user,
        "pollingInitialMs": 2000, "pollingMaxMs": 10000,
    }}
