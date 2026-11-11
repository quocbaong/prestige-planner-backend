# Chat Service

Node.js 20 and Express service for text conversations between organizers and vendors and between Event attendees and organizers. It stores conversations in PostgreSQL, uses Socket.IO and Redis for realtime updates, and exchanges events through Kafka.

See [API.md](API.md) for REST and Socket.IO contracts. Commands below use the backend repository root unless another directory is stated.

## Prerequisites and configuration

- Node.js `>=20 <21` for local development; the Docker image uses Node 20.
- PostgreSQL `chat_db` and its `chat_owner` role, Redis, Kafka and Auth JWKS.
- Event and Order internal APIs for Event conversations; Marketplace internal API for service and booking conversations.
- A Kafka topic for Chat events. The publisher has automatic topic creation disabled; provision the topic before publishing. In the supplied Compose configuration, the Marketplace Chat metrics configuration declares `prestige-planner.chat.events.v1` when enabled.

| Variable | Purpose | Local default |
| --- | --- | --- |
| `PORT` | HTTP and Socket.IO port | `8089` (`8080` in Docker) |
| `CHAT_DB_HOST`, `CHAT_DB_PORT`, `CHAT_DB_NAME`, `CHAT_DB_USER`, `CHAT_DB_PASSWORD` | Chat PostgreSQL connection | `localhost`, `55432`, `chat_db`, `chat_owner`, `local-chat-only` |
| `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD` | Redis connection | `localhost`, `6379`, `local-redis-only` |
| `AUTH_JWKS_URI`, `AUTH_ISSUER` | JWT signature and issuer verification | `http://localhost:8081/.well-known/jwks.json`, `http://localhost:8081` |
| `EVENT_SERVICE_URL`, `EVENT_COMPATIBILITY_TOKEN` | Event verification and lifecycle dates | `http://localhost:8083`; token must be configured |
| `ORDER_SERVICE_URL`, `TICKET_COMPATIBILITY_TOKEN` | Attendee registration status from Order | `http://localhost:8085`; token must be configured |
| `MARKETPLACE_INTERNAL_URL`, `CHAT_MARKETPLACE_INTERNAL_TOKEN` | Service/booking verification and lifecycle dates | `http://localhost:8087`; token must be configured |
| `KAFKA_BROKERS` | Comma-separated Kafka brokers | `localhost:9092` |
| `ORDER_EVENTS_TOPIC`, `CHAT_ORDER_EVENTS_GROUP` | Order event consumer topic and group | `prestige-planner.order.events.v1`, `chat-service-order-v1` |
| `CHAT_EVENTS_TOPIC` | Shared Chat outbox topic | `prestige-planner.chat.events.v1` |
| `GATEWAY_CORS_ALLOWED_ORIGINS`, `CHAT_SOCKET_PROXY_ORIGINS` | Allowed browser and proxy Socket.IO origins | `http://localhost:5173`, empty proxy list |
| `LOG_LEVEL` | Set to `silent` to suppress service logs; other values leave logging enabled | `info` |

Compose sets Docker hostnames and supplies local token defaults where defined. Configure matching service tokens and real secrets for the target environment; `CHAT_MARKETPLACE_INTERNAL_TOKEN` must match Marketplace. Never commit credentials to source control.

## Run locally

From `chat-service`, install dependencies and configure the environment variables for the running dependencies:

```powershell
cd D:\prestige-planner\prestige-planner-backend\chat-service
npm ci
npm run migrate
npm start
```

Migrations must run before startup. Startup checks the SLA schema and activates SLA tracking on first startup; it does not apply migrations automatically. On activation, conversations that already have messages are marked ineligible for new SLA tracking. In a rollout, stop old Chat instances before activating the new version so they cannot write untracked messages after that boundary.

### Docker Compose

With the required infrastructure running and environment configured, from the backend root:

```powershell
docker compose --profile communication build chat-service
docker compose --profile communication run --rm --no-deps chat-service npm run migrate
docker compose --profile core --profile communication up -d chat-service
```

`--no-deps` on the migration command assumes PostgreSQL is already running. The application container is started separately after the migration. For an existing PostgreSQL volume without `chat_db` and `chat_owner`, `scripts/init-chat-database.sh` can initialize them inside `core-postgres`; it requires `CHAT_DB_PASSWORD` to match the Chat configuration. Review the script before using it against an existing database.

## Migration lifecycle

Migration filenames have unique increasing timestamps and are recorded in `pgmigrations`. Keep the baseline and subsequent migrations in version control. Once a migration has been applied to a shared environment, add a new migration for further changes instead of editing, renaming or removing the applied file.

For a production Compose deployment, provision the database and role, configure production secrets, build the intended image, and run migrations before starting the new Chat version:

```sh
docker compose -f docker-compose.yml -f docker-compose.prod.yml --profile communication build chat-service
docker compose -f docker-compose.yml -f docker-compose.prod.yml --profile communication run --rm --no-deps chat-service npm run migrate
```

For an existing database, back up the database and apply the migrations before starting the new version. The migration runner applies files not already recorded; it does not require deleting a PostgreSQL volume. Marketplace also needs a `cancelled_at` column for booking lifecycle data; its current JPA configuration manages the corresponding entity schema independently of Chat migrations.

## Tests

From `chat-service`:

```powershell
npm run lint
node --test test/outbox-publisher.test.js test/contactFilter.test.js test/auth.test.js test/health.test.js
```

`npm test` runs all discovered Node tests, including `test/rest.integration.test.js`. That integration test requires `CHAT_DB_PASSWORD` and access to a PostgreSQL `chat_db`; it creates a uniquely named schema, runs migrations there and drops the schema in cleanup. Its default local connection uses port `55432`. It starts local mock HTTP dependencies for the relevant REST scenarios.

To run the REST integration test inside Compose with the current source test mounted into the image, from the backend root:

```powershell
docker compose --profile communication build chat-service
docker compose --profile communication run --rm --no-deps -v "${PWD}\chat-service\test\rest.integration.test.js:/app/scripts/rest.integration.test.js:ro" --entrypoint node chat-service --test scripts/rest.integration.test.js
```

PostgreSQL must be running. Adding `-e CHAT_TEST_KAFKA_BROKERS=kafka:9092` to the `run` command enables optional Kafka checks that create temporary topics and consumer groups and attempt to remove them during cleanup. `test/realtime-presence-redis.integration.test.js` is optional and runs when `CHAT_TEST_REAL_REDIS=1` with Redis settings supplied.

## Lifecycle and integrations

- **Event attendee:** Chat checks Event ownership and Order registration status. The Kafka consumer handles `registration.confirmed`; a matching existing `PRE_SALE` participant is upgraded to `TICKET_HOLDER` after a fresh Order check. Events are deduplicated through the inbox.
- **Vendor SLA:** Tracking begins after the feature is activated, excluding conversations with earlier messages. A vendor's first response to an organizer inquiry is measured against 24 hours. The worker marks unanswered inquiries overdue every 15 minutes and recalculates the 30-day/minimum-10 window. Admin-confirmed spam is excluded. Marketplace consumes `VendorChatMetricsUpdated` to populate its ranking inputs.
- **Lifecycle:** A service inquiry or negotiation closes after 14 days without messages and archives after 30 days closed; it can be reopened during that window. Event conversations archive seven days after Event end. Bookings use cancellation time plus 14 days when cancelled, otherwise Event end plus 14 days. A missing reliable date is marked for manual review, while `is_disputed` prevents automatic archive. The worker checks approximately every 15 minutes; unavailable upstream services leave the conversation unchanged for retry. No purge job is implemented by this worker.
- **Outbox:** New user messages and `MessageReceived` are saved in the same transaction. The shared publisher sends `MessageReceived` and `VendorChatMetricsUpdated` to `CHAT_EVENTS_TOPIC`; delivery is at least once, so consumers must handle duplicates. Message event bodies are filtered for contact information. The Chat implementation does not send unread-message email.
- **Realtime:** Socket.IO uses the Redis adapter and maintains user presence across instances. Messages are written through REST, with realtime delivery and sequence-based synchronization after reconnect.

## Health and logs

`/actuator/health/liveness` and `/actuator/health/readiness` are internal operational endpoints. `/api/v1/chat/health` and `/api/v1/chat/ready` require a bearer token. Readiness checks PostgreSQL, Redis and the Order Kafka consumer after it starts; it does not prove every downstream API or the outbox publisher is healthy.

Compose logs can be inspected from the backend root:

```powershell
docker compose --profile communication logs --tail=100 chat-service
```
