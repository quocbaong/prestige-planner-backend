# Local database ownership

Local Phase 2 deliberately uses two PostgreSQL containers:

| Service boundary | Host | Database | Login |
|---|---|---|---|
| Legacy compatibility | `core-postgres:5432` | `legacydb` | `legacy_owner` |
| Order sample | `core-postgres:5432` | `orderdb` | `order_owner` |
| Payment | `payment-postgres:5432` | `paymentdb` | `payment_owner` |

The default passwords in Compose are development-only placeholders. Production values are injected from the secret store and are never copied into an image or committed file. A login to the other container is rejected because the role is not present there; `scripts/verify-db-isolation.ps1` proves this with both directions.
