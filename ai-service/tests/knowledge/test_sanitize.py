import pytest
from app.knowledge.sanitize import SensitiveContent, sanitize


@pytest.mark.parametrize("secret", [
    "api_key=abcdefghijklmnop123456",
    "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.signature",
    "payment_token=example-secret",
    "-----BEGIN PRIVATE KEY-----",
    "Bearer abcdefghijklmnop1234",
    "00020101021238570010A0000007270127",
    "https://payos.vn/checkout/abc",
    "mật khẩu: secret123",
])
def test_secrets_blocked(secret):
    with pytest.raises(SensitiveContent):
        sanitize(secret)


def test_redacts_pii_and_keeps_prices_and_times():
    result = sanitize("Liên hệ: test@example.com, 0901234567. Giá 100.000đ lúc 19:30")
    assert "test@example.com" not in result
    assert "0901234567" not in result
    assert "100.000đ" in result and "19:30" in result
