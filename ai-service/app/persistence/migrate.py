"""Apply immutable ordered SQL migrations to the configured AI database."""

from dataclasses import dataclass
from hashlib import sha256
from pathlib import Path

from psycopg import Connection

from app.config import Settings
from app.persistence.db import create_pool

MIGRATIONS_DIR = Path(__file__).resolve().parents[2] / "migrations"


@dataclass(frozen=True)
class Migration:
    filename: str
    checksum: str
    sql: str


def load_migrations(directory: Path) -> list[Migration]:
    migrations = []
    for path in sorted(directory.glob("*.sql")):
        content = path.read_bytes()
        migrations.append(
            Migration(path.name, sha256(content).hexdigest(), content.decode("utf-8"))
        )
    if not migrations:
        raise ValueError("No SQL migrations found")
    return migrations


def pending_migrations(
    migrations: list[Migration], applied: list[tuple[str, str]]
) -> list[Migration]:
    if len(applied) > len(migrations):
        raise ValueError("Applied migration is missing from disk")
    for index, (filename, checksum) in enumerate(applied):
        migration = migrations[index]
        if filename != migration.filename:
            raise ValueError(f"Migration history differs at {filename}")
        if checksum != migration.checksum:
            raise ValueError(f"Checksum changed for applied migration {filename}")
    return migrations[len(applied):]


def migrate(connection: Connection, migrations: list[Migration]) -> int:
    with connection.transaction():
        connection.execute("SELECT pg_advisory_xact_lock(721980034185)")
        connection.execute("""
            CREATE TABLE IF NOT EXISTS schema_migrations (
                filename TEXT PRIMARY KEY,
                checksum TEXT NOT NULL,
                applied_at TIMESTAMPTZ NOT NULL DEFAULT now()
            )
        """)
        applied = connection.execute(
            "SELECT filename, checksum FROM schema_migrations ORDER BY filename"
        ).fetchall()
        pending = pending_migrations(migrations, applied)
        for migration in pending:
            connection.execute(migration.sql, prepare=False)
            connection.execute(
                "INSERT INTO schema_migrations (filename, checksum) VALUES (%s, %s)",
                (migration.filename, migration.checksum),
            )
    return len(pending)


def main() -> None:
    migrations = load_migrations(MIGRATIONS_DIR)
    with create_pool(Settings.from_environment()) as pool, pool.connection() as connection:
        count = migrate(connection, migrations)
    print(f"Applied {count} migration(s).")


if __name__ == "__main__":
    main()
