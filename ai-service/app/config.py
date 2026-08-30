"""Environment configuration for the dependency-free AI skeleton boundary."""

import os
from dataclasses import dataclass


@dataclass(frozen=True, slots=True)
class Settings:
    app_env: str = "local"
    port: int = 8090
    log_level: str = "INFO"
    service_name: str = "ai-service"

    @classmethod
    def from_environment(cls) -> "Settings":
        raw_port = os.getenv("PORT", "8090")
        try:
            port = int(raw_port)
        except ValueError as error:
            raise ValueError("PORT must be an integer between 1 and 65535") from error
        if not 1 <= port <= 65535:
            raise ValueError("PORT must be an integer between 1 and 65535")
        return cls(
            app_env=os.getenv("APP_ENV", "local"),
            port=port,
            log_level=os.getenv("LOG_LEVEL", "INFO").upper(),
            service_name=os.getenv("SERVICE_NAME", "ai-service"),
        )
