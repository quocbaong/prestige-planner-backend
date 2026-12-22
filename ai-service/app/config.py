"""Environment configuration for the dependency-free AI skeleton boundary."""

import os
from dataclasses import dataclass, field, fields
from decimal import Decimal, InvalidOperation
from urllib.parse import urlsplit


class Secret:
    """A credential revealed only by explicit request."""

    __slots__ = ("_value",)

    def __init__(self, value: str = "") -> None:
        self._value = value

    def reveal(self) -> str:
        return self._value

    def __repr__(self) -> str:
        return "Secret('********')"

    __str__ = __repr__

    def __eq__(self, other: object) -> bool:
        return isinstance(other, Secret) and self._value == other._value


@dataclass(frozen=True, slots=True)
class Settings:
    app_env: str = "local"
    port: int = 8090
    log_level: str = "INFO"
    service_name: str = "ai-service"
    ai_enabled: bool = False
    ai_chat_enabled: bool = False
    ai_rag_enabled: bool = False
    ai_knowledge_enabled: bool = False
    ai_knowledge_self_review_enabled: bool = False
    ai_knowledge_max_sources_per_event: int = 10
    ai_knowledge_max_active_jobs_per_scope: int = 2
    ai_rag_top_k: int = 6
    ai_rag_chunk_tokens: int = 600
    ai_rag_chunk_overlap: int = 80
    ai_embedding_index_version: str = ""
    ai_event_access_timeout_seconds: int = 3
    ai_knowledge_encryption_key: Secret = field(default_factory=Secret)
    ai_knowledge_encryption_previous_keys: Secret = field(default_factory=Secret)
    ai_personal_tools_enabled: bool = False
    ai_copilot_enabled: bool = False
    ai_copilot_generation_output_tokens: int = 3000
    ai_image_openai_enabled: bool = False
    ai_image_openai_model: str = "gpt-image-2"
    ai_banner_vision_provider: str = "openai"
    ai_banner_vision_model: str = "gpt-5.4-mini"
    ai_banner_vision_fallback_provider: str = "gemini"
    ai_banner_vision_fallback_model: str = "gemini-3.8-flash"
    ai_image_cf_account_id: str = ""
    ai_image_cf_api_token: Secret = field(default_factory=Secret)
    ai_image_cf_model: str = "@cf/black-forest-labs/flux-2-klein-4b"
    ai_image_neuron_daily_cap: int = 9900
    ai_image_banner_aspect_ratio: str = "16:9"
    ai_image_request_timeout_seconds: int = 90
    ai_banner_run_deadline_seconds: int = 180
    ai_provider: str = ""
    ai_inference_providers: str = "deepseek,gemini"
    ai_model: str = ""
    ai_thinking_mode: str = ""
    ai_base_url: str = ""
    deepseek_model: str = "deepseek-flash"
    gemini_model: str = "gemini-3.8-flash"
    gemini_embedding_model: str = "gemini-embedding-001"
    gemini_embedding_dim: int = 768
    embedding_provider: str = "gemini"
    embedding_model: str = ""
    embedding_dimensions: int = 768
    deepseek_api_key: Secret = field(default_factory=Secret)
    gemini_api_key: Secret = field(default_factory=Secret)
    openai_api_key: Secret = field(default_factory=Secret)
    ai_db_host: str = ""
    ai_db_port: int = 5432
    ai_db_name: str = ""
    ai_db_user: str = ""
    ai_db_password: Secret = field(default_factory=Secret)
    auth_jwks_uri: str = ""
    auth_issuer: str = ""
    ai_service_audience: str = "ai-service"
    auth_service_audience: str = "auth-service"
    order_service_audience: str = "order-service"
    ticket_service_audience: str = "ticket-service"
    event_service_audience: str = "event-service"
    ai_tool_timeout_seconds: int = 3
    ai_tool_max_rounds: int = 3
    ai_tool_max_calls: int = 6
    ai_tool_output_max_bytes: int = 16384
    auth_internal_url: str = ""
    chat_internal_url: str = ""
    event_internal_url: str = ""
    order_internal_url: str = ""
    ticket_internal_url: str = ""
    service_client_secret_ai_service: Secret = field(default_factory=Secret)
    service_jwt_ttl_seconds: int = 300
    ai_max_queue_depth: int = 1000
    ai_worker_concurrency: int = 20
    ai_lease_seconds: int = 30
    ai_heartbeat_seconds: int = 10
    ai_run_deadline_seconds: int = 90
    ai_provider_timeout_seconds: int = 20
    ai_max_transient_retries: int = 2
    ai_max_schema_repairs: int = 1
    ai_quota_daily: int = 30
    ai_quota_per_minute: int = 5
    ai_quota_concurrent_per_user: int = 2
    ai_daily_cost_limit: Decimal | None = None
    ai_org_cost_limit: Decimal | None = None
    ai_pricing_config: str = ""
    ai_result_encryption_key: Secret = field(default_factory=Secret)
    ai_artifact_retention_hours: int = 24
    ai_result_retention_days: int = 7
    ai_result_after_ack_retention_hours: int = 24
    ai_metadata_retention_days: int = 90
    ai_purge_target_hours: int = 24
    ai_log_redaction_enabled: bool = True

    def __post_init__(self):
        if self.ai_image_cf_model != "@cf/black-forest-labs/flux-2-klein-4b":
            raise ValueError("Unsupported AI_IMAGE_CF_MODEL")

    @classmethod
    def from_environment(cls) -> "Settings":
        defaults = cls()
        values = {}
        for item in fields(cls):
            name = item.name.upper()
            raw = os.getenv(name)
            if raw is None or raw == "":
                continue
            default = getattr(defaults, item.name)
            try:
                if isinstance(default, Secret):
                    value = Secret(raw)
                elif isinstance(default, bool):
                    if raw.lower() not in {"true", "false"}:
                        raise ValueError
                    value = raw.lower() == "true"
                elif isinstance(default, int):
                    value = int(raw)
                    minimum = 0 if item.name in {
                        "ai_max_transient_retries", "ai_max_schema_repairs"
                    } else 1
                    if value < minimum or (
                        item.name in {"port", "ai_db_port"} and value > 65535
                    ):
                        raise ValueError
                elif item.name in {"ai_daily_cost_limit", "ai_org_cost_limit"}:
                    value = Decimal(raw)
                    if not value.is_finite() or value <= 0:
                        raise ValueError
                else:
                    value = raw
                values[item.name] = value
            except (ValueError, InvalidOperation):
                if name == "PORT":
                    raise ValueError("PORT must be an integer between 1 and 65535") from None
                raise ValueError(f"Invalid {name}") from None
        values["log_level"] = values.get("log_level", defaults.log_level).upper()
        if values["log_level"] not in {"CRITICAL", "ERROR", "WARNING", "INFO", "DEBUG", "NOTSET"}:
            raise ValueError("Invalid LOG_LEVEL")
        for name, maximum in (("ai_max_transient_retries", 2), ("ai_max_schema_repairs", 1),
                              ("ai_tool_timeout_seconds", 3), ("ai_tool_max_rounds", 3),
                              ("ai_tool_max_calls", 6), ("ai_tool_output_max_bytes", 16384),
                              ("ai_copilot_generation_output_tokens", 3000)):
            if values.get(name, getattr(defaults, name)) > maximum:
                raise ValueError(f"Invalid {name.upper()}")
        for name, allowed in (
            ("ai_provider", {"deepseek", "gemini"}),
            ("embedding_provider", {"gemini"}),
            ("ai_banner_vision_provider", {"openai", "gemini", "disabled"}),
            ("ai_banner_vision_fallback_provider", {"gemini", "disabled"}),
        ):
            value = values.get(name, getattr(defaults, name))
            if value and value not in allowed:
                raise ValueError(f"Invalid {name.upper()}")
        providers = values.get("ai_inference_providers", defaults.ai_inference_providers).split(",")
        if any(p.strip() not in {"deepseek", "gemini"} for p in providers):
            raise ValueError("Invalid AI_INFERENCE_PROVIDERS")
        if values.get("ai_rag_chunk_overlap", defaults.ai_rag_chunk_overlap) >= values.get(
            "ai_rag_chunk_tokens", defaults.ai_rag_chunk_tokens
        ):
            raise ValueError("Invalid AI_RAG_CHUNK_OVERLAP")
        url = values.get("ai_base_url", "")
        if url:
            try:
                parsed = urlsplit(url)
                if (
                    parsed.scheme != "https"
                    or parsed.hostname not in {
                        "api.deepseek.com", "generativelanguage.googleapis.com"
                    }
                    or parsed.username is not None
                    or parsed.password is not None
                    or parsed.port not in (None, 443)
                ):
                    raise ValueError
            except ValueError:
                raise ValueError("Invalid AI_BASE_URL") from None
        return cls(**values)
