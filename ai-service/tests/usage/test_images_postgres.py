import os
from concurrent.futures import ThreadPoolExecutor
from datetime import UTC, date, datetime
from decimal import Decimal
from threading import Barrier
from uuid import uuid4

import psycopg
import pytest
from app.copilot.settings import BANNER_DAILY_LIMIT, get_banner_daily_limit, set_setting
from app.persistence.db import serializable
from app.persistence.migrate import MIGRATIONS_DIR, load_migrations, migrate
from app.usage.images import (
    charge_banner,
    commit_neurons,
    refund_banner,
    release_neurons,
    reserve_neurons,
    set_exhausted,
)
from psycopg import sql
from psycopg_pool import ConnectionPool

DAY = date(2026, 11, 29)
NOW = datetime(2026, 11, 29, 23, 59, tzinfo=UTC)
AMOUNT = Decimal("625.2")


@pytest.fixture
def image_db():
    dsn = os.environ.get("AI_DB_TEST_DSN")
    if not dsn:
        pytest.skip("AI_DB_TEST_DSN is not set")
    schema = "image_test_" + uuid4().hex
    with psycopg.connect(dsn, autocommit=True) as admin:
        admin.execute(sql.SQL("CREATE SCHEMA {}").format(sql.Identifier(schema)))
        try:
            admin.execute(sql.SQL("SET search_path TO {}").format(sql.Identifier(schema)))
            migrate(admin, load_migrations(MIGRATIONS_DIR))
            with ConnectionPool(dsn, kwargs={"options": f"-c search_path={schema}"}) as pool:
                yield admin, pool
        finally:
            admin.execute(sql.SQL("DROP SCHEMA {} CASCADE").format(sql.Identifier(schema)))


def test_concurrent_neuron_holds_and_exhaustion(image_db):
    admin, pool = image_db
    admin.execute("INSERT INTO ai_image_neuron_usage (day, used) VALUES (%s, 9000)", (DAY,))
    barrier = Barrier(2)

    def attempt():
        barrier.wait()
        return serializable(pool, lambda conn: reserve_neurons(conn, day=DAY, amount=AMOUNT))

    with ThreadPoolExecutor(max_workers=2) as executor:
        first = executor.submit(attempt)
        second = executor.submit(attempt)
        results = [first.result(), second.result()]
    assert sum(result.allowed for result in results) == 1
    hold = next(result.reservation for result in results if result.allowed)
    serializable(pool, lambda conn: commit_neurons(conn, hold, 1))
    assert admin.execute(
        "SELECT used, reserved FROM ai_image_neuron_usage WHERE day = %s", (DAY,)
    ).fetchone() == (Decimal("9156.3"), 0)
    admission = serializable(pool, lambda conn: reserve_neurons(conn, day=DAY, amount=AMOUNT))
    assert admission.allowed
    serializable(pool, lambda conn: set_exhausted(conn, DAY))
    serializable(pool, lambda conn: release_neurons(conn, admission.reservation))
    assert admin.execute(
        "SELECT used, reserved FROM ai_image_neuron_usage WHERE day = %s", (DAY,)
    ).fetchone() == (9900, 0)


def test_banner_quota_uses_fresh_setting_and_refunds(image_db):
    admin, pool = image_db
    generations = [uuid4() for _ in range(3)]
    for generation in generations:
        admin.execute(
            """
            INSERT INTO generation_artifacts (id, requester_ref, type, encrypted_input, expires_at)
            VALUES (%s, 'organizer', 'BANNER', %s, now() + interval '24 hours')
            """,
            (generation, b"test"),
        )

    def charge(generation):
        return serializable(
            pool, lambda conn: charge_banner(
                conn, generation, "organizer", get_banner_daily_limit(conn), now=NOW,
            ),
        )

    assert get_banner_daily_limit(admin) == 5
    assert charge(generations[0]).allowed
    seeded_at = admin.execute(
        "SELECT updated_at FROM ai_settings WHERE setting_key = %s", (BANNER_DAILY_LIMIT,)
    ).fetchone()[0]
    set_setting(admin, BANNER_DAILY_LIMIT, "1", updated_by="admin")
    assert not charge(generations[1]).allowed
    assert charge(generations[0]).allowed
    serializable(pool, lambda conn: refund_banner(conn, generations[0]))
    serializable(pool, lambda conn: refund_banner(conn, generations[0]))
    assert charge(generations[1]).allowed
    assert not charge(generations[2]).allowed
    assert dict(admin.execute("SELECT generation_id, state FROM ai_banner_quota")) == {
        generations[0]: "REFUNDED", generations[1]: "CHARGED",
    }
    value, value_type, actor, updated_at = admin.execute(
        """
        SELECT setting_value, value_type, updated_by, updated_at
        FROM ai_settings WHERE setting_key = %s
        """,
        (BANNER_DAILY_LIMIT,),
    ).fetchone()
    assert (value, value_type, actor) == ("1", "integer", "admin")
    assert updated_at > seeded_at
