"""Connection pool and short transaction boundary for the AI database."""

from collections.abc import Iterator
from contextlib import contextmanager

from psycopg import Connection, IsolationLevel, errors
from psycopg.conninfo import make_conninfo
from psycopg_pool import ConnectionPool

from app.config import Settings


def create_pool(settings: Settings) -> ConnectionPool:
    if not all((settings.ai_db_host, settings.ai_db_name, settings.ai_db_user)):
        raise ValueError("AI_DB_HOST, AI_DB_NAME and AI_DB_USER are required")
    conninfo = make_conninfo(
        host=settings.ai_db_host,
        port=settings.ai_db_port,
        dbname=settings.ai_db_name,
        user=settings.ai_db_user,
        password=settings.ai_db_password.reveal(),
    )
    return ConnectionPool(conninfo, open=False)


@contextmanager
def transaction(pool: ConnectionPool) -> Iterator[Connection]:
    """Use for database work only; exit before any network or model call."""
    with pool.connection() as connection, connection.transaction():
        yield connection



def serializable(pool: ConnectionPool, work, attempts: int = 5):
    """Run `work(connection)` in its own SERIALIZABLE transaction, retrying the whole transaction
    on a serialization failure (the budget/quota module requires this isolation level)."""
    last: errors.SerializationFailure | None = None
    for _ in range(attempts):
        with pool.connection() as connection:
            previous = connection.isolation_level
            connection.isolation_level = IsolationLevel.SERIALIZABLE
            try:
                with connection.transaction():
                    return work(connection)
            except errors.SerializationFailure as exc:
                last = exc
            finally:
                connection.isolation_level = previous
    raise last
