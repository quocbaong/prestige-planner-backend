import json
import time
from contextlib import nullcontext

import httpx
import jwt
import pytest
from app.api import admin_settings
from app.config import Settings
from app.copilot.settings import BANNER_DAILY_LIMIT
from app.main import create_app
from app.security.jwks import JwksCache, get_jwks
from cryptography.hazmat.primitives.asymmetric import rsa
from fastapi.testclient import TestClient

PATH = "/api/v1/admin/settings/ai"
USER_ID = "ad147ed6-568c-40b0-a392-e152f446ef56"
SUBJECT = "user@example.test"
IDEMPOTENCY_KEY = "admin-settings:save.1"


def setting(value):
    return {"settingKey": BANNER_DAILY_LIMIT, "settingValue": value, "valueType": "integer"}


class FakeSettingsStore:
    def __init__(self):
        self.rows = {BANNER_DAILY_LIMIT: ("5", "integer", "migration", 0)}
        self.replays = {}
        self.calls = 0
        self.writes = 0

    def execute(self, query, params=()):
        self.calls += 1
        sql = query.lstrip()
        if sql.startswith("INSERT INTO ai_settings"):
            key, value, actor = params
            self.writes += 1
            self.rows[key] = (value, "integer", actor, self.writes)
        elif sql.startswith("SELECT pg_advisory_xact_lock"):
            return None
        elif sql.startswith("SELECT request_hash, response_ref FROM ai_idempotency_keys"):
            self.replay = self.replays.get(params)
        elif sql.startswith("INSERT INTO ai_idempotency_keys"):
            actor, operation, key, digest, response = params
            scope = (actor, operation, key)
            assert scope not in self.replays
            self.replays[scope] = (digest, response)
        else:
            assert sql.startswith("SELECT setting_key, setting_value, value_type FROM ai_settings")
        return self

    def fetchone(self):
        return self.replay

    def fetchall(self):
        return [(key, value, kind) for key, (value, kind, _, _) in sorted(self.rows.items())]


@pytest.fixture(scope="module")
def signing_key():
    return rsa.generate_private_key(public_exponent=65537, key_size=2048)


@pytest.fixture
def api(monkeypatch, signing_key):
    monkeypatch.setenv("AUTH_ISSUER", "test-issuer")
    jwk = json.loads(jwt.algorithms.RSAAlgorithm.to_jwk(signing_key.public_key()))
    jwk["kid"] = "test"
    cache = JwksCache(
        "https://auth/jwks",
        transport=httpx.MockTransport(lambda _: httpx.Response(200, json={"keys": [jwk]})),
    )
    app = create_app(Settings())
    app.dependency_overrides[get_jwks] = lambda: cache
    store = FakeSettingsStore()
    monkeypatch.setattr(admin_settings, "create_pool", lambda _: nullcontext(store))
    monkeypatch.setattr(admin_settings, "transaction", nullcontext)

    def headers(role, *, user_id=USER_ID, subject=SUBJECT):
        token = jwt.encode(
            {"iss": "test-issuer", "exp": time.time() + 300, "typ": "access",
             "userId": user_id, "sub": subject, "role": role},
            signing_key,
            algorithm="RS256",
            headers={"kid": "test"},
        )
        return {
            "Authorization": f"Bearer {token}",
            "X-Correlation-ID": "admin-settings-test",
            "Idempotency-Key": IDEMPOTENCY_KEY,
        }

    with TestClient(app) as client:
        yield client, headers, store


def test_admin_reads_and_updates_banner_quota(api):
    client, headers, store = api
    admin = headers("ADMIN")
    seeded = client.get(PATH, headers=admin)
    assert seeded.status_code == 200
    assert seeded.json() == [setting("5")]

    updated = client.post(PATH, headers=admin, json=setting("7"))
    assert updated.status_code == 200
    assert updated.content == b""
    assert store.rows[BANNER_DAILY_LIMIT] == ("7", "integer", USER_ID, 1)

    read = client.get(PATH, headers=admin)
    assert read.status_code == 200
    assert read.json() == [setting("7")]


def test_same_key_replays_without_writing_or_reverting_a_newer_setting(api):
    client, headers, store = api
    admin = headers("ADMIN")
    first = client.post(PATH, headers=admin, json=setting("7"))
    original_row = store.rows[BANNER_DAILY_LIMIT]
    reordered = dict(reversed(list(setting("7").items())))

    replay = client.post(PATH, headers=admin, json=reordered)
    assert first.status_code == replay.status_code == 200
    assert first.content == replay.content == b""
    assert store.rows[BANNER_DAILY_LIMIT] == original_row
    assert store.writes == 1

    next_save = client.post(
        PATH, headers=admin | {"Idempotency-Key": "another-save"}, json=setting("8")
    )
    assert next_save.status_code == 200
    assert client.post(PATH, headers=admin, json=setting("7")).status_code == 200
    assert store.rows[BANNER_DAILY_LIMIT] == ("8", "integer", USER_ID, 2)


def test_same_key_with_different_body_conflicts(api):
    client, headers, store = api
    admin = headers("ADMIN")
    assert client.post(PATH, headers=admin, json=setting("7")).status_code == 200

    conflict = client.post(PATH, headers=admin, json=setting("8"))
    assert conflict.status_code == 409
    assert conflict.json() == {
        "code": "IDEMPOTENCY_CONFLICT",
        "message": "Idempotency key conflict",
        "correlationId": "admin-settings-test",
        "details": [],
    }
    assert store.rows[BANNER_DAILY_LIMIT] == ("7", "integer", USER_ID, 1)


def test_same_key_is_scoped_to_actor(api):
    client, headers, store = api
    first_admin = headers("ADMIN")
    second_user_id = "second-admin"
    second_admin = headers("ADMIN", user_id=second_user_id, subject="second-admin@example.test")
    assert client.post(PATH, headers=first_admin, json=setting("7")).status_code == 200
    assert client.post(PATH, headers=second_admin, json=setting("8")).status_code == 200
    assert store.rows[BANNER_DAILY_LIMIT] == ("8", "integer", second_user_id, 2)


def test_replay_checks_current_admin_role(api):
    client, headers, store = api
    assert client.post(PATH, headers=headers("ADMIN"), json=setting("7")).status_code == 200
    calls = store.calls

    denied = client.post(PATH, headers=headers("ORGANIZER"), json=setting("7"))
    assert denied.status_code == 403
    assert denied.json()["code"] == "AI_FEATURE_FORBIDDEN"
    assert store.calls == calls


@pytest.mark.parametrize("key", [None, "", "a" * 65, "bad key", "bad/key"])
def test_admin_setting_requires_valid_idempotency_key(api, key):
    client, headers, store = api
    admin = headers("ADMIN")
    if key is None:
        admin.pop("Idempotency-Key")
    else:
        admin["Idempotency-Key"] = key

    response = client.post(PATH, headers=admin, json=setting("7"))
    assert response.status_code == 422
    assert response.json() == {
        "code": "AI_INPUT_INVALID",
        "message": "Invalid input",
        "correlationId": "admin-settings-test",
        "details": [{"field": "header.Idempotency-Key", "reason": "Invalid value"}],
    }
    assert store.calls == 0


@pytest.mark.parametrize("field,value", [
    ("settingValue", "0"), ("settingValue", "11"), ("settingValue", "x"),
    ("settingValue", 7), ("settingKey", "AI_IMAGE_GOOGLE_ENABLED"),
    ("valueType", "string"), ("updatedBy", "other-user"),
])
def test_admin_setting_rejects_invalid_body(api, field, value):
    client, headers, store = api
    response = client.post(PATH, headers=headers("ADMIN"), json=setting("7") | {field: value})
    assert response.status_code == 422
    assert response.json() == {
        "code": "AI_INPUT_INVALID",
        "message": "Invalid input",
        "correlationId": "admin-settings-test",
        "details": [{"field": f"body.{field}", "reason": "Invalid value"}],
    }
    assert store.calls == 0


@pytest.mark.parametrize("role,status,code", [
    ("ORGANIZER", 403, "AI_FEATURE_FORBIDDEN"),
    ("ATTENDEE", 403, "AI_FEATURE_FORBIDDEN"),
    (None, 401, "AUTHENTICATION_REQUIRED"),
])
def test_admin_settings_require_admin_access_token(api, role, status, code):
    client, headers, store = api
    authorization = headers(role) if role else {"X-Correlation-ID": "admin-settings-test"}
    for response in (
        client.get(PATH, headers=authorization),
        client.post(PATH, headers=authorization, json=setting("7")),
    ):
        assert response.status_code == status
        error = response.json()
        assert set(error) == {"code", "message", "correlationId", "details"}
        assert error["code"] == code
        assert error["correlationId"] == "admin-settings-test"
        assert error["details"] == []
    assert store.calls == 0
