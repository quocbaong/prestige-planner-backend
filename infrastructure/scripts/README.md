# Architecture and runtime verification commands

From `prestige-planner-backend`:

```powershell
docker-compose.exe --profile all up -d --build
./infrastructure/scripts/verify-phase2-sample.ps1
./infrastructure/scripts/verify-db-isolation.ps1
./infrastructure/scripts/verify-phase2.ps1
```

The sample script calls only the internal Phase 2 verification hook. It tracks the generated `eventId`, waits for the Outbox/Kafka/Inbox flow, replays that exact event, and proves `delivery_count` increases while the Inbox row and side effect remain unique. The script is safe to run repeatedly against the same local database. `InboxConsumerTest` provides the corresponding unit-level guard. The database isolation script must print two `PASS` lines for the cross-database login attempts.

`verify-phase2.ps1` is the legacy all-stack gate. It runs architecture, contract and Maven checks, Chat npm checks, provisions or reuses `ai-service/.venv`, installs the pinned AI development requirements, runs the independent AI Ruff/pytest/pip-audit checks, validates Compose, executes the runtime sample and database isolation checks, verifies Gateway upstream health, and requires the separate Spring, Chat, and AI/infra Prometheus targets to be UP. AI is never included in the Maven reactor.
