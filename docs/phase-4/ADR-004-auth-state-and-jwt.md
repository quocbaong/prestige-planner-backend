# ADR-004: Auth state, events and asymmetric JWT

Status: Accepted for Phase 4.

OTP values use the existing Redis deployment with five-minute TTLs, so resend/verify and password reset survive process restart and work across Auth replicas. Refresh sessions, revocation and login audit are durable in `auth_db`. No correctness-relevant Auth state is held only in memory.

Auth owns credentials and creates `UserRegistered` plus its Outbox row in the same local PostgreSQL transaction. The publisher provides at-least-once delivery. User consumes the event through a transactional Inbox keyed by `eventId`; profile creation is idempotent. REST is only used to compose the existing login response after the event-created profile exists and is never a substitute for `UserRegistered`.

Access tokens are RS256. Auth creates and persists its signing key in `auth_db`; the private key is never configured in Gateway, User or legacy. Public keys are exposed at `/.well-known/jwks.json`. Gateway and User verify from JWKS. Legacy accepts the new JWKS-backed token during coexistence while retaining old HMAC verification only for rollback-issued tokens.

No MFA, OAuth, Vendor, membership or new permission model is introduced.
