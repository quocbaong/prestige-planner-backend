# Chat Service

Independent Node.js 20 and Express service for Prestige Planner chat capabilities.

```powershell
npm ci
npm test
npm run lint
```

Before starting the service, create `chat_db` and run the migrations as a separate step:

```sh
npm run migrate
npm start
```

The migration command uses the same `CHAT_DB_HOST`, `CHAT_DB_PORT`, `CHAT_DB_NAME`,
`CHAT_DB_USER`, and `CHAT_DB_PASSWORD` settings as the service. With Compose, build
the image and run `docker compose --profile communication run --rm chat-service npm run migrate`
before starting chat-service. For an existing PostgreSQL volume, run
`scripts/init-chat-database.sh` inside the core-postgres container with
`CHAT_DB_PASSWORD` set to the same value as chat-service; it does not reset existing data.
For example, from the backend directory in PowerShell, with an unquoted
`CHAT_DB_PASSWORD` value set in `.env`:

```powershell
$env:CHAT_DB_PASSWORD = ((Get-Content .env | Where-Object { $_ -match '^CHAT_DB_PASSWORD=' } | Select-Object -First 1) -split '=', 2)[1]
docker cp scripts/init-chat-database.sh prestige-planner-core-postgres-1:/tmp/init-chat-database.sh
docker compose exec -T -e CHAT_DB_PASSWORD core-postgres sh /tmp/init-chat-database.sh
```

The service exposes internal operational health endpoints at `/actuator/health/liveness`
and `/actuator/health/readiness`. The Gateway endpoints `/api/v1/chat/health` and
`/api/v1/chat/ready` require a valid bearer token. Readiness checks PostgreSQL and Redis.
