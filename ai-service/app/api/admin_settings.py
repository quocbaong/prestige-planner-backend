"""Administrator-only AI settings."""

from typing import Annotated, Literal

from fastapi import APIRouter, Depends, Request, Response
from pydantic import BaseModel, ConfigDict, Field

from app.api.internal_runs import Key, LimitedBodyRoute
from app.copilot.settings import BANNER_DAILY_LIMIT, set_setting
from app.core.errors import AiError
from app.persistence.db import create_pool, transaction
from app.persistence.repositories.idempotency import lock_and_find, record, request_hash
from app.security.user_auth import Principal, require_user

router = APIRouter(prefix="/api/v1/admin/settings/ai", route_class=LimitedBodyRoute)
UPDATE_OPERATION = "updateAiSetting"


class Setting(BaseModel):
    settingKey: str
    settingValue: str
    valueType: str


class SettingUpdate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    settingKey: Literal[BANNER_DAILY_LIMIT]
    settingValue: str = Field(strict=True, pattern=r"^(?:[1-9]|10)$")
    valueType: Literal["integer"]


async def require_admin(principal: Annotated[Principal, Depends(require_user)]) -> Principal:
    if principal.role != "ADMIN":
        raise AiError("AI_FEATURE_FORBIDDEN", 403, "Forbidden")
    return principal


def list_settings(connection) -> list[Setting]:
    rows = connection.execute(
        "SELECT setting_key, setting_value, value_type FROM ai_settings ORDER BY setting_key"
    ).fetchall()
    return [
        Setting(settingKey=key, settingValue=value, valueType=kind) for key, value, kind in rows
    ]


@router.get("", dependencies=[Depends(require_admin)])
def get_settings(request: Request) -> list[Setting]:
    with create_pool(request.app.state.settings) as pool, transaction(pool) as connection:
        return list_settings(connection)


@router.post("", response_class=Response)
def upsert_setting(
    body: SettingUpdate,
    request: Request,
    principal: Annotated[Principal, Depends(require_admin)],
    key: Key,
) -> Response:
    actor = principal.userId
    digest = request_hash(body.model_dump(mode="json"))
    with create_pool(request.app.state.settings) as pool, transaction(pool) as connection:
        if lock_and_find(connection, actor, UPDATE_OPERATION, key, digest) is None:
            set_setting(connection, body.settingKey, body.settingValue, updated_by=actor)
            record(connection, actor, UPDATE_OPERATION, key, digest, "")
    return Response(status_code=200)
