# AI Service — Phase 10 Python/FastAPI skeleton

AI Service is an independent Python 3.12 + FastAPI operational boundary. It
is outside the Maven reactor, just as Chat is outside Maven with its own Node
toolchain.

Local development uses port `8090`; Docker listens on internal port `8080`.
The only public contract in this phase is:

- `GET /actuator/health/liveness`
- `GET /actuator/health/readiness`
- `GET /actuator/prometheus`

Health readiness is intentionally independent of databases, Kafka, Redis, AWS,
model credentials, or the Internet. The service emits JSON structured logs,
propagates `X-Correlation-Id`, and uses Uvicorn's normal SIGTERM/SIGINT
graceful shutdown behavior. Request bodies, tokens, secrets, prompts, and user
data are not logged.

## Scope and boundary

This is a migration skeleton, not an AI feature implementation. It has no
persistence and does not include a model provider, model API key, embedding,
vector database, RAG, recommendation, forecasting, sentiment analysis,
copilot, agent/tool calling, Chat integration, Kafka, Redis, AWS SDK, ORM, or
business endpoint. It never reads or writes another service's database.

Potential future AI-owned metadata includes execution metadata, AI-owned
prompt/template metadata, non-secret provider configuration, evaluation
results, and approved RAG/index metadata. AI does not own User, Event, Ticket,
Order, Payment, Chat conversation/message, or Notification delivery data.
Future cross-service references use UUIDs through approved REST/event
contracts. Adding persistence requires a new ADR; the JPA-first ADR continues
to apply to Java services that own business persistence.

## Local checks

```powershell
py -3.12 -m venv ai-service\.venv
.\ai-service\.venv\Scripts\python.exe -m pip install --upgrade pip
.\ai-service\.venv\Scripts\python.exe -m pip install -r ai-service\requirements.txt -r ai-service\requirements-dev.txt
.\ai-service\.venv\Scripts\python.exe -m ruff check ai-service
.\ai-service\.venv\Scripts\python.exe -m ruff format --check ai-service
.\ai-service\.venv\Scripts\python.exe -m pytest ai-service\tests
.\ai-service\.venv\Scripts\python.exe -m pip_audit -r ai-service\requirements-dev.txt
```

Run locally from the repository root with:

```powershell
.\ai-service\.venv\Scripts\python.exe -m uvicorn app.main:app --app-dir ai-service --host 127.0.0.1 --port 8090
```

The Docker image installs only `requirements.txt`, runs as non-root `ai`, and
has a standard-library healthcheck. Build independently with:

```powershell
docker build --file ai-service\Dockerfile ai-service
```
