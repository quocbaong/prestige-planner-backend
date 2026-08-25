# Payment Service

Phase 7 independent Payment/Finance service. The service owns the extracted
transaction, withdrawal, balance projection, payment settings and finance
report read model in `payment_db`.

- Local port: 8086
- Docker port: 8080 (Docker DNS name: payment-service)
- Profiles: local, docker, prod
- Health: /actuator/health/liveness, /actuator/health/readiness
- Flyway history: `payment_flyway_schema_history`
- Public compatibility routes: `/api/v1/organizer/finance/**`,
  `/api/v1/organizer/reports/financial`, `/api/v1/admin/finance/**`, and
  `/api/v1/admin/dashboard/finance`
- Internal provider contract: `POST /api/v1/internal/payments/authorize`

Payment has no Order/Ticket/User database connection or foreign key. IDs from
those domains are opaque UUID references. The balance is the existing
projection formula, not a ledger, escrow, payout, refund, reconciliation or
real provider implementation.
