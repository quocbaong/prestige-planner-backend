import json
from datetime import UTC, datetime, timedelta

import httpx
import pytest
from app.config import Settings
from app.integrations.auth_grants import AuthorizationRevoked, AuthorizationUnavailable, GrantClient


class Tokens:
    async def get_token(self, audience, scope):
        assert (audience, scope) == ("auth-service", "auth:ai-grant:issue")
        return "service-secret"


@pytest.mark.anyio
async def test_grant_request_and_deadline(caplog):
    deadline = datetime.now(UTC) + timedelta(seconds=60)
    def handler(request):
        assert request.url.path.endswith("/ai-authorizations/ref/grants")
        assert request.headers["authorization"] == "Bearer service-secret"
        assert json.loads(request.content) == {"runId": "run", "audience": "ticket-service",
                                               "scopes": ["ticket:read"]}
        return httpx.Response(200, json={"grantToken": "grant-secret",
                                         "expiresAt": deadline.isoformat()})
    subject = GrantClient(Settings(auth_internal_url="http://auth"), Tokens(),
                          httpx.MockTransport(handler))
    result = await subject.issue("ref", "run", "ticket-service", ["ticket:read"], deadline)
    assert result.token.reveal() == "grant-secret"
    assert "grant-secret" not in repr(result) + str(result) + caplog.text
    assert "service-secret" not in caplog.text
    with pytest.raises(AuthorizationUnavailable) as error:
        await subject.issue("ref", "run", "ticket-service", ["ticket:read"],
                            deadline - timedelta(seconds=1))
    assert "grant-secret" not in str(error.value)


@pytest.mark.anyio
@pytest.mark.parametrize("status,error", [(403, AuthorizationRevoked), (409, AuthorizationRevoked),
                                         (500, AuthorizationUnavailable)])
async def test_grant_error(status, error):
    subject = GrantClient(Settings(auth_internal_url="http://auth"), Tokens(),
                          httpx.MockTransport(lambda request: httpx.Response(status)))
    with pytest.raises(error):
        await subject.issue("ref", "run", "ticket-service", ["ticket:read"], datetime.now(UTC))


@pytest.mark.anyio
async def test_grant_timeout():
    def handler(request):
        raise httpx.ReadTimeout("grant-secret")
    subject = GrantClient(Settings(auth_internal_url="http://auth"), Tokens(),
                          httpx.MockTransport(handler))
    with pytest.raises(AuthorizationUnavailable, match="^Authorization unavailable$"):
        await subject.issue("ref", "run", "ticket-service", ["ticket:read"], datetime.now(UTC))
