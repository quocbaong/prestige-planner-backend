# ADR-002: Chat Service is a polyglot Node.js service

- Status: Accepted
- Date: 2026-08-27
- Scope: Chat Service Phase 9 migration skeleton
- Related: `docs/phase-8.5/ADR-001-jpa-first-persistence-standard.md`

## Context

Marketplace and Chat have no business implementation to extract from the
legacy monolith. The existing Chat directory was a Spring Boot skeleton, but
the future Chat runtime is better represented by a small Node.js service and
must not inherit the feature, persistence, or infrastructure implementation of
the unrelated Zora Chat service.

## Decision

Chat Service is an independent Node.js 20 + Express 4 application using
JavaScript CommonJS, npm, and `package-lock.json`. It exposes only liveness,
readiness, and a minimal Prometheus process metric in Phase 9. The Express app
is separated from its `http.createServer(app)` listener, and the listener has
graceful SIGTERM/SIGINT shutdown.

Chat is a skeleton migration boundary only. It has no conversation/message or
group implementation, WebSocket/Socket.IO, database, ORM, database SDK,
KafkaJS, S3 SDK, notification integration, or UI. Persistence is deferred to a
future Chat roadmap and requires a separate ADR choosing either a DynamoDB SDK
or PostgreSQL with Prisma/TypeORM. Chat will not read another service's
database; future references use UUIDs and approved REST/event contracts.

Marketplace remains Java 21 + Spring Boot. The JPA-first ADR continues to
apply to Java microservices with business persistence. Chat is a language/runtime
exception, not permission to add JDBC to Java services.

Chat is not a Maven module. Its build/test commands are npm commands, while
Marketplace and the other Java services remain in the Maven reactor. Docker
service names, internal port 8080, Compose profiles, health paths, OpenAPI
health contract, and disabled Gateway route flags remain the integration
boundary.

## Consequences

- Java reactor and Chat npm lifecycle are explicit and independently testable.
- Chat has no persistence readiness dependency, so readiness can be UP without
  database, Kafka, AWS, or service credentials.
- A future feature roadmap must decide persistence, business APIs, WebSocket,
  and security contracts before implementation.
- The architecture verifier must check Chat by package.json and must reject
  Java/POM, ORM/database SDK, KafkaJS, S3, and Socket.IO artifacts.

## Verification

Run `npm --prefix chat-service ci`, `npm --prefix chat-service test`, and
`npm --prefix chat-service run lint`. Run the Marketplace Maven module test,
the full Java reactor, architecture verification/regression tests, OpenAPI
validation, Compose config checks, and Docker/runtime health checks from the
Phase 9 prompt. Gateway tests prove both skeleton route flags are disabled by
default, are enabled only intentionally, and do not alter legacy fallback or
WebSocket routing.
