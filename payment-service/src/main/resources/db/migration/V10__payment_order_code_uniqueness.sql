-- A gateway order code identifies exactly one payment. Two rows sharing one code make the webhook
-- lookup ambiguous: Spring Data returns more than one result and the callback becomes a 500 that
-- eventually loses its retries. The replacement for the old non-unique index is partial because a
-- row that has not been given a gateway code yet is still a valid local intent.
DROP INDEX IF EXISTS idx_payment_authorizations_provider_order;

CREATE UNIQUE INDEX IF NOT EXISTS uq_payment_authorizations_provider_order
    ON payment_authorizations(provider, provider_order_code)
    WHERE provider_order_code IS NOT NULL;
