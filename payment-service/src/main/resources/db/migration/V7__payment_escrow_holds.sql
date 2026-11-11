-- Escrow: money from a verified payment waits here until an admin releases it, and every status the
-- money passed through keeps its actor, its reason and the journal entry that moved it.
--
-- No foreign keys, like the rest of this schema: escrow_transitions is written only next to its hold and
-- only inside the same transaction, and the CHECKs below are single-row invariants rather than
-- cross-table references. Every statement is idempotent so the file can be replayed, which is what makes
-- it safe to re-run against an existing database the way V5 is re-run by the integration test.

CREATE TABLE IF NOT EXISTS escrow_holds (
    id UUID PRIMARY KEY,
    registration_id UUID NOT NULL,
    organizer_id UUID NOT NULL,
    amount NUMERIC(19,2) NOT NULL,
    fee_amount NUMERIC(19,2) NOT NULL DEFAULT 0,
    net_amount NUMERIC(19,2) NOT NULL DEFAULT 0,
    status VARCHAR(30) NOT NULL,
    held_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    released_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_escrow_holds_amount CHECK (amount >= 0),
    -- The carve-out can never exceed what was held, and before a release it is untouched at zero.
    CONSTRAINT chk_escrow_holds_split CHECK (fee_amount >= 0 AND net_amount >= 0 AND fee_amount + net_amount <= amount)
);

-- One hold per registration: a webhook that arrives twice must not freeze the same money twice.
CREATE UNIQUE INDEX IF NOT EXISTS uq_escrow_holds_registration ON escrow_holds(registration_id);
CREATE INDEX IF NOT EXISTS idx_escrow_holds_status ON escrow_holds(status);

CREATE TABLE IF NOT EXISTS escrow_transitions (
    id UUID PRIMARY KEY,
    hold_id UUID NOT NULL,
    from_status VARCHAR(30),
    to_status VARCHAR(30) NOT NULL,
    actor_id UUID,
    reason TEXT,
    journal_entry_id UUID,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_escrow_transitions_hold ON escrow_transitions(hold_id, occurred_at);
