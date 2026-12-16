# Prestige Planner backend

Microservice backend for Prestige Planner. Each service owns its HTTP controllers, request/response DTOs, Kafka producers/consumers, persistence model, migrations, and deployment image. Kafka is one shared broker, while domain topics are declared by the service that owns them.

## Services

- `gateway-service` — public API gateway
- `auth-service`, `user-service` — identity and profiles
- `event-service`, `ticket-service`, `order-service`, `payment-service` — event commerce
- `notification-service` — notifications and email delivery
- `marketplace-service`, `chat-service`, `ai-service` — optional independently deployable services

HTTP requests for web and mobile are documented in `postman/`. Controllers and DTOs remain the source of truth. Kafka topic declarations live in the corresponding Java services; Outbox/Inbox delivery guarantees remain service-owned.

## Kafka package ownership

Kafka message-flow code is organized inside every participating service in the
same style:

```text
kafka/
├── event/     # service-owned outgoing or incoming message types
├── producer/  # Kafka publishers, including transactional outbox publishers
└── consumer/  # Kafka listeners
```

Spring Kafka infrastructure such as topic provisioning, listener factories,
retry, and DLQ policies lives in the service's top-level `config/` package.

Auth owns `UserRegisteredEvent`, `UserVerificationChangedEvent`, and
`AuthOtpRequestedEvent`. Event owns its event lifecycle and invitation messages;
Order owns `RegistrationConfirmedEvent`; Payment owns
`WithdrawalProcessedEvent`. User and Notification keep their own incoming event
models and consumers instead of importing Java classes from another service.

The event classes define the JSON payload. Outbox entities and repositories remain
under `entity/` and `repository/` because they are persistence infrastructure,
not Kafka message contracts.

## Build and test

```powershell
mvn verify
npm --prefix chat-service ci
npm --prefix chat-service test
```

AI Service commands are documented in `ai-service/README.md`.

Architecture guardrails can be run from this directory:

```powershell
powershell -ExecutionPolicy Bypass -File scripts/verify-architecture.ps1
powershell -ExecutionPolicy Bypass -File scripts/test-verify-architecture.ps1
powershell -ExecutionPolicy Bypass -File scripts/verify-db-isolation.ps1
```

## Local Docker

Copy `.env.example` to `.env`, replace the required local values, then start the complete stack:

```powershell
docker compose --profile all up -d --build
```

Add monitoring when needed:

```powershell
docker compose -f docker-compose.yml -f docker-compose.observability.yml --profile all up -d --build
```

PostgreSQL databases are initialized by `init-databases.sh`. Each Java service then owns its Flyway migrations. Kafka topic creation is performed by Spring Kafka `NewTopic` declarations in Auth, Event, Order, Payment, and Notification services; broker auto-creation remains disabled.

## Single VPS or EC2 deployment

This repository uses Docker Compose rather than Terraform for a single-host deployment. On a fresh Ubuntu 24.04 server, copy `docker-compose*.yml`, `init-databases.sh`, `scripts/` and `deploy/` to `/opt/prestige-planner` and run `sh scripts/vps-setup.sh` as root. It installs Docker, Caddy (`deploy/Caddyfile`) and rclone, opens only ports 22/80/443, adds swap, creates the `deploy` user, schedules the daily off-site backup (`scripts/offsite-backup.sh`), and generates `.env` with random secrets; fill the `__FILL_ME__` values it leaves.

Images are built by the **Deploy backend** GitHub Actions workflow (`.github/workflows/deploy-backend.yml`, run by hand with a chosen branch), pushed to GHCR as `ghcr.io/<owner>/prestige-planner-<service>:<commit sha>`, and deployed over SSH. The server never builds. To deploy or roll back by hand on the server:

```bash
IMAGE_TAG=<full commit sha> sh ./scripts/deploy.sh   # pull that commit's images
BUILD_LOCAL=1 sh ./scripts/deploy.sh                 # fallback: build on the server
```

The script backs up the databases first, starts the commit's images, waits until every service is ready, and only then retags them `:deployed` (what `docker-compose.prod.yml` runs when `IMAGE_TAG` is unset), records the tag in `.deployed-tag`, and prunes unused images older than 7 days. If the new version does not become ready, it prints the failing services' logs and starts the version in `.deployed-tag` again (set `AUTO_ROLLBACK=0` to stop that); the deploy still fails, and database migrations the new version already applied are not undone — restore from the pre-deploy backup if needed. The workflow starts it with `DEPLOY_DETACH=1`, which runs the deploy in its own session on the server (log in `.deploy-logs/`) and only follows it over SSH, so a dropped connection or a cancelled job cannot stop it halfway or skip the rollback; while such a deploy runs, a re-run of the workflow refuses to copy new scripts over it.

Deploy and automatic rollback first wait for infrastructure, including Kafka, to become healthy. They then start Spring services in pairs (auth/user, ticket/marketplace, event/notification, gateway/payment). Starting the gateway alongside payment lets PayOS reach the webhook during registration. The final step starts order and the remaining services, checks the entire stack and probes the gateway. Each stage proceeds as soon as it is ready. Set `READY_TIMEOUT_SECONDS` in the deploy process environment to change the polling limit (720 seconds per stage). Spring probes allow 480 seconds for cold starts, then check every 10 seconds with a 5-second timeout and 15 retries.

Run `python tests/smoke_deploy.py` with a local Docker Engine to build and start a disposable stack. It uses temporary credentials and volumes, skips PayOS webhook registration and trace sampling, checks gateway readiness, then removes the test stack. Use `--config-only` to validate the merged settings and dependency order without starting containers.

If a stage fails, check the healthcheck history and service logs in `.deploy-logs/`. The tag in `.deployed-tag` records the last successful deployment. After a failed rollback, verify the running containers with `docker ps -a` and run `sh scripts/health-check.sh` before assuming the gateway is available.

Before images are built, the workflow runs `scripts/check-migrations.sh`, which fails when one service has two Flyway migrations with the same version. The **PR checks** workflow runs it on every pull request too.

The production override removes host access to PostgreSQL, Kafka UI, and other data services. Gateway binds to `127.0.0.1:8080`; terminate HTTPS with Caddy, Nginx, or the cloud load balancer and proxy to that address. Open only ports 22, 80, and 443 in the VPS firewall or EC2 security group. Restrict SSH to trusted source addresses.

Monitoring is optional and binds its user-facing ports to loopback. Access Grafana through an authenticated HTTPS reverse proxy or an SSH tunnel.

## Backup and restore

Create compressed PostgreSQL backups:

```bash
sh ./scripts/backup-databases.sh
```

Copy backups off the server. A backup stored only on the same VPS/EC2 disk is not a disaster-recovery copy.

Restore is intentionally guarded because it replaces database contents:

```bash
CONFIRM_RESTORE=RESTORE_PRESTIGE_DATABASES \
  sh ./scripts/restore-databases.sh backups/core.sql.gz backups/payment.sql.gz
```

Always verify the target host and take a fresh backup before restoring.

## Release checklist

1. Run Java, Chat, and AI tests.
2. Run `docker compose config` for local and production combinations.
3. Exercise Auth, Event, Order, Payment, and Notification requests from Postman.
4. Create and copy database backups off-host.
5. Deploy and run `sh scripts/health-check.sh`.
6. Confirm service health, Kafka consumers, database persistence, logs, and alerts.
