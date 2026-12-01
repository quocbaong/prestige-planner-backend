import pytest
from app.copilot.settings import BANNER_DAILY_LIMIT, get_banner_daily_limit, set_setting
from app.core.errors import AiError


class FakeSettingsConnection:
    def __init__(self):
        self.row = ("5", "integer", "migration")

    def execute(self, sql, params):
        if sql.startswith("SELECT"):
            assert params == (BANNER_DAILY_LIMIT,)
            return self
        assert "updated_at = EXCLUDED.updated_at" in sql
        key, value, actor = params
        assert key == BANNER_DAILY_LIMIT
        self.row = (value, "integer", actor)

    def fetchone(self):
        return self.row[:2]


def test_setting_reads_fresh_and_records_actor():
    connection = FakeSettingsConnection()
    assert get_banner_daily_limit(connection) == 5
    assert set_setting(connection, BANNER_DAILY_LIMIT, "10", updated_by="admin-1") == 10
    assert connection.row == ("10", "integer", "admin-1")
    assert get_banner_daily_limit(connection) == 10
    assert set_setting(connection, BANNER_DAILY_LIMIT, 1, updated_by="admin-2") == 1
    assert get_banner_daily_limit(connection) == 1


@pytest.mark.parametrize(
    ("key", "value"),
    [
        (BANNER_DAILY_LIMIT, 0),
        (BANNER_DAILY_LIMIT, 11),
        (BANNER_DAILY_LIMIT, "abc"),
        (BANNER_DAILY_LIMIT, True),
        (BANNER_DAILY_LIMIT, 5.0),
        ("AI_IMAGE_GOOGLE_ENABLED", "1"),
    ],
)
def test_reject_invalid_setting(key, value):
    connection = FakeSettingsConnection()
    with pytest.raises(AiError) as exc:
        set_setting(connection, key, value, updated_by="admin")
    assert exc.value.code == "AI_INPUT_INVALID"
    assert exc.value.http_status == 422
    assert connection.row == ("5", "integer", "migration")
