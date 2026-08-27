# Local database ownership

Local Phase 2 deliberately uses two PostgreSQL containers:

| Service boundary | Host | Database | Login |
|---|---|---|---|
| Order sample | `core-postgres:5432` | `orderdb` | `order_owner` |
| Auth | `core-postgres:5432` | `auth_db` | `auth_owner` |
| User | `core-postgres:5432` | `user_db` | `user_owner` |
| Event | `core-postgres:5432` | `event_db` | `event_owner` |
| Ticket | `core-postgres:5432` | `ticket_db` | `ticket_owner` |
| Notification | `core-postgres:5432` | `notification_db` | `notification_owner` |
| Payment | `payment-postgres:5432` | `paymentdb` | `payment_owner` |

The default passwords in Compose are development-only placeholders. Production values are injected from the secret store and are never copied into an image or committed file. A login to the other container is rejected because the role is not present there; `scripts/verify-db-isolation.ps1` proves this with both directions.
