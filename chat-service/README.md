# Chat Service

Phase 9 migration skeleton: an independent Node.js 20 + Express 4 service.
This is a polyglot runtime decision, not a Chat feature implementation.

- Local port: 8089
- Docker port: 8080 (Docker DNS name: `chat-service`)
- Build/test: `npm ci`, `npm test`, and `npm run lint`
- Health: `/actuator/health/liveness`, `/actuator/health/readiness`
- Metrics foundation: `/actuator/prometheus`

Only health and basic operational middleware are public in this phase. There
are no conversation, participant, message, attachment, read/delivery,
WebSocket, Socket.IO, business, database, Kafka, AWS, or UI implementations.

The planned ownership boundary is Conversation, Participant/membership,
Message, Attachment metadata, and Read/delivery state. Chat does not own user
profiles, ticket/order/payment data, notification delivery, AI execution, or
future object-storage file binaries. Future cross-service references will use
UUIDs and approved REST/event contracts; Chat will not read another service's
database.

Persistence is deliberately deferred. Phase 9 adds no ORM, database driver,
database SDK, schema, `chat_db`, or shared database access. A future Chat
roadmap must use a separate ADR to select DynamoDB SDK or PostgreSQL with
Prisma/TypeORM. The JPA-first ADR continues to govern Java services with
business persistence and is not a reason to add JDBC to any Java service.
