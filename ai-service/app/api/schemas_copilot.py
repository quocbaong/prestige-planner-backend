"""Public generation commands and projection."""

from datetime import UTC, datetime
from typing import Annotated

from pydantic import Field

from app.copilot.schemas import ClosedModel

GENERATION_PATH = "/api/v1/ai/organizer/generations"


class GenerationVersion(ClosedModel):
    expectedVersion: Annotated[int, Field(ge=1)]


def utc_timestamp(value: datetime) -> str:
    return value.astimezone(UTC).isoformat().replace("+00:00", "Z")


def generation_response(row: dict, result: dict | None) -> dict:
    artifact = result["artifact"] if result is not None else None
    expires_at = utc_timestamp(row["expires_at"])
    generation_id = str(row["id"])
    if artifact is not None and row["type"] == "BANNER":
        artifact = {
            **artifact,
            "images": [
                {
                    **image,
                    "expiresAt": expires_at,
                    "url": f"{GENERATION_PATH}/{generation_id}/images/{image['imageId']}",
                }
                for image in artifact["images"]
            ],
        }
    response = {
        "id": generation_id,
        "type": row["type"],
        "status": row["status"],
        "version": row["version"],
        "createdAt": utc_timestamp(row["created_at"]),
        "expiresAt": expires_at,
        "artifact": artifact,
        "missingFields": result["missingFields"] if result else [],
        "suggestions": result.get("suggestions", []) if result else [],
        "assumptions": result["assumptions"] if result else [],
        "warnings": result["warnings"] if result else [],
        "sourceRevision": row["source_revision"],
        "formRevision": row["form_revision"],
        "errorCode": row["error_code"],
        "retryable": bool(row["retryable"]),
    }
    if row["retry_of"] is not None:
        response["retryOf"] = str(row["retry_of"])
    return response
