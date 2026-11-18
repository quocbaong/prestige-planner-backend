# AI Service

Independent Python 3.12 and FastAPI service for Prestige Planner AI capabilities.

AI owns its PostgreSQL database. Migrations use pinned psycopg and psycopg-pool
with ordered SQL files and a `schema_migrations` filename/SHA-256 ledger. Set
`AI_DB_HOST`, `AI_DB_PORT`, `AI_DB_NAME`, `AI_DB_USER`, and `AI_DB_PASSWORD`,
then run `python -B -m app.persistence.migrate`. The runner serializes concurrent
executions, validates the complete applied history, and applies pending files in a
transaction. Never edit or remove an applied migration: add a new expand-contract
migration instead. Do not reset a database volume to apply changes. Pool
transactions are for short database operations only; exit them before network calls.

Database integration tests require a disposable AI database via `AI_DB_TEST_DSN`;
without it they are skipped. The test creates and drops an isolated schema there.

```powershell
py -3.12 -m venv .venv
.\.venv\Scripts\python -m pip install -r requirements-dev.txt
.\.venv\Scripts\python -m pytest
.\.venv\Scripts\python -m ruff check app tests
```

The service exposes operational health and metrics endpoints on port `8080` in Docker. Public AI routing remains controlled by the Gateway route configuration.

Run the contract schema suite from `ai-service`:

```powershell
npm install
node --test contracts/contract-schema.test.cjs
```
