-- Webhook receipt log. One row per (provider, gateway event), written before anything moves.
--
-- The unique key is the idempotency boundary, and it has to be a database constraint rather than a
-- read-then-write in Java: a gateway retries a delivery until it gets a 2xx, so two copies of the same
-- body can arrive at the same instant. Only one of them can insert, the other blocks on the index and
-- then sees a conflict -- which is what makes "the ledger moves once" true under concurrency.
--
-- Deliberately no foreign keys, matching the rest of this schema (pinned by
-- PaymentServicePostgresIntegrationTest): rows are never deleted and nothing here is read across tables
-- in a way a constraint would protect. Every statement is idempotent so the file can be replayed.

CREATE TABLE IF NOT EXISTS webhook_events (
    id UUID PRIMARY KEY,
    provider VARCHAR(50) NOT NULL,
    provider_event_id VARCHAR(200) NOT NULL,
    order_code VARCHAR(200),
    amount NUMERIC(19,2),
    status VARCHAR(20),
    -- What this service did with the event, recorded rather than inferred: a webhook refused for an amount
    -- mismatch still has to leave a trail that survives the response code.
    outcome VARCHAR(50),
    received_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_webhook_events_provider_event
    ON webhook_events(provider, provider_event_id);

-- The gateway can only echo back its own id for the payment -- no registration id, nothing this platform
-- minted -- so the callback is unmappable unless the authorisation row kept it. PaymentFinanceService
-- already returns result.paymentId() to the caller, but upsert never stored it.
ALTER TABLE payment_authorizations ADD COLUMN IF NOT EXISTS provider_order_code VARCHAR(200);
CREATE INDEX IF NOT EXISTS idx_payment_authorizations_provider_order
    ON payment_authorizations(provider, provider_order_code);
