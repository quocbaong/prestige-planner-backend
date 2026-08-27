# ADR-003: AI Service is a polyglot Python/FastAPI service

- Status: Accepted
- Date: 2026-08-27
- Scope: AI Service Phase 10 migration skeleton
- Related: `docs/phase-8.5/ADR-001-jpa-first-persistence-standard.md`, `docs/phase-9/ADR-002-polyglot-chat-nodejs.md`

## Context

AI has no implementation in the legacy monolith to extract. The previous AI
directory was only a Spring Boot skeleton, but the future AI roadmap needs a
runtime that is a natural home for model integration, ML pipelines, RAG, and
data-science tooling. Phase 10 is an architecture migration and foundation,
not an AI feature delivery phase.

## Decision

AI Service uses Python 3.12, FastAPI, Uvicorn, and a minimal pinned dependency
set. It is an independent process outside the Maven reactor, with its own
`requirements.txt`, development requirements, `pyproject.toml`, Ruff checks,
pytest suite, Dockerfile, and dependency audit. It exposes only liveness,
readiness, and Prometheus operational metrics on the existing service paths.

The base service has no persistence, database credentials, ORM, broker/cache/
cloud SDK, Internet/model-provider call, model API key, model framework,
embedding/vector store, RAG, recommendation, forecasting, sentiment,
copilot, agent/tool calling, Chat integration, UI, or business endpoint.
Readiness must remain UP without any external dependency. JSON structured
logging, correlation ID propagation, and normal Uvicorn graceful shutdown are
part of the skeleton boundary.

The Gateway keeps `/api/v1/ai/**` disabled by default. When disabled, the path
is deliberately blocked at the Gateway rather than falling through to the
legacy monolith. Enabling the upstream route requires an explicit flag and a
future approved contract; Phase 10 does not enable it in local, Docker, or
production defaults.

The JPA-first ADR remains fully applicable to Java microservices with business
persistence. AI is not a Java service and currently has no persistence, so it
does not use JPA. If AI persistence is approved later, it requires a separate
ADR and an explicit ownership/schema decision. AI will never write another
service's business data directly; future references use UUIDs over approved
REST/event contracts.

## Boundary and deferred ownership

Potential future AI-owned metadata includes AI execution metadata,
AI-owned prompt/template metadata, non-secret model/provider configuration,
evaluation results, and approved RAG/index metadata. AI does not own User
profiles, Events, Tickets, Orders, Payments, Chat conversations/messages, or
Notification delivery.

Business AI roadmap work is deferred: provider integration, model selection,
RAG/indexing, embeddings, vector storage, recommendation, forecasting,
dynamic pricing, sentiment, copilot, agents, and ChatAI integration.

## Consequences and technical debt

- Python has an independent build, test, lint, and security-audit lifecycle;
  the root build documentation must run Maven, npm Chat, and Python AI gates
  separately.
- The service has no persistence or model execution to keep the readiness
  contract reliable and cheap during migration.
- There is no AI business API yet. A future feature release must define its
  OpenAPI/event contract, authorization, data ownership, secrets policy,
  model-provider failure behavior, and persistence ADR before traffic is
  enabled.
- The existing migration plan's future `ai_db` topology is not provisioned by
  Phase 10; schema and credentials remain deferred.

## Integration contract

Docker keeps service name `ai-service` and internal port `8080`; standalone
local development uses `8090`. Compose includes the `ai` and `all` profiles,
passes only `APP_ENV`, `PORT`, and `LOG_LEVEL`, and uses the readiness endpoint
for health. The OpenAPI contract is explicitly draft/not-public and contains
only the three endpoints implemented by this skeleton.
