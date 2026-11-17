import os
from concurrent.futures import ThreadPoolExecutor
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from threading import Barrier
from uuid import uuid4

import psycopg
import pytest
from app.persistence.migrate import MIGRATIONS_DIR, load_migrations, migrate
from app.usage.budget import reserve
from app.usage.pricing import BudgetUnavailable
from psycopg import IsolationLevel, errors, sql


def test_concurrent_reservations_respect_cap():
    dsn = os.environ.get("AI_DB_TEST_DSN")
    if not dsn:
        pytest.skip("AI_DB_TEST_DSN is not set")
    schema = "ai_usage_test_" + uuid4().hex
    ids = [uuid4() for _ in range(6)]
    with psycopg.connect(dsn, autocommit=True) as admin:
        admin.execute(sql.SQL("CREATE SCHEMA {} ").format(sql.Identifier(schema)))
        try:
            admin.execute(sql.SQL("SET search_path TO {} ").format(sql.Identifier(schema)))
            migrate(admin, load_migrations(MIGRATIONS_DIR))
            for run_id in ids:
                admin.execute(
                    """INSERT INTO ai_runs (id,turn_id,conversation_id,source_message_id,
                    source_service,operation_key,attempt,requester_ref,feature,authorization_mode,
                    status,deadline_at,correlation_id)
                    VALUES (%s,%s,%s,%s,'chat',%s,1,'u','CHAT','USER','QUEUED',now(),'c')""",
                    (run_id, uuid4(), uuid4(), uuid4(), str(run_id)),
                )
            barrier = Barrier(len(ids))

            def attempt(run_id):
                barrier.wait()
                for _ in range(20):
                    try:
                        with psycopg.connect(dsn, options=f"-c search_path={schema}") as conn:
                            conn.isolation_level = IsolationLevel.SERIALIZABLE
                            reserve(conn, run_id=run_id, requester_ref="u", organization_ref=None,
                                    feature="CHAT", amount=Decimal("1"), daily_limit=Decimal("2"),
                                    expires_at=datetime.now(UTC) + timedelta(minutes=5))
                        return True
                    except errors.SerializationFailure:
                        continue
                    except BudgetUnavailable:
                        return False
                raise AssertionError("serialization retries exhausted")

            with ThreadPoolExecutor(max_workers=len(ids)) as executor:
                results = list(executor.map(attempt, ids))
            assert sum(results) == 2
        finally:
            admin.execute(sql.SQL("DROP SCHEMA {} CASCADE").format(sql.Identifier(schema)))
