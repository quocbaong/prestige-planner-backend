-- A terminal payment link is not proof that no money arrived: the payer can complete a transfer
-- while the link is being cancelled, and the gateway's "payment.succeeded" callback can be lost.
-- These columns keep such a row under reconciliation until the gateway gives a definitive answer.
-- They are not an expiry date for the refund obligation; they only make the retry cadence durable.
ALTER TABLE payment_authorizations
    ADD COLUMN IF NOT EXISTS reconciliation_attempts INT NOT NULL DEFAULT 0;
ALTER TABLE payment_authorizations
    ADD COLUMN IF NOT EXISTS next_reconciliation_at TIMESTAMPTZ;
ALTER TABLE payment_authorizations
    ADD COLUMN IF NOT EXISTS reconciled_at TIMESTAMPTZ;

-- The normal reconciliation query is "what is due next?"; this partial index keeps that question
-- cheap without making the service scan every historical cancellation.
CREATE INDEX IF NOT EXISTS idx_payment_authorizations_terminal_recheck
    ON payment_authorizations(next_reconciliation_at)
    WHERE status IN ('CANCELLED', 'EXPIRED', 'FAILED')
      AND reconciled_at IS NULL;

-- The existing per-minute pass and the daily audit both filter by status and age. Partial indexes keep
-- those two queues cheap even when the authorisation table is mostly settled history.
CREATE INDEX IF NOT EXISTS idx_payment_authorizations_pending_reconcile
    ON payment_authorizations(updated_at)
    WHERE status = 'PENDING' AND provider_order_code IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_payment_authorizations_recent_unsettled
    ON payment_authorizations(updated_at)
    WHERE status <> 'SUCCEEDED' AND provider_order_code IS NOT NULL;

-- Existing terminal rows are deliberately left unresolved. The audit pass will look at the recent
-- ones first; a historical row that already lost its money is still better found late than hidden
-- by a migration that claims it was checked.
