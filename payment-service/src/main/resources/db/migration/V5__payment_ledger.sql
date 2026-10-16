-- Payment ledger: chart of accounts, journal entries, and the lines that make each entry balance.
-- Append-only: a mistake is corrected with a reversing entry, never by rewriting a past line.
-- Deliberately no foreign keys, matching the rest of this payment-owned schema: every table here is
-- written and read only by this service, rows are never deleted, and the zero-FK rule is pinned by
-- PaymentServicePostgresIntegrationTest. The CHECK below is an invariant on a single row, not a
-- cross-table reference, so it does not conflict with that rule.
--
-- Every statement here is idempotent so the file can be replayed against an existing database.

CREATE TABLE IF NOT EXISTS ledger_accounts (
    code VARCHAR(50) PRIMARY KEY,
    name VARCHAR(200) NOT NULL,
    type VARCHAR(20) NOT NULL
);

INSERT INTO ledger_accounts(code, name, type) VALUES
    ('CASH_AT_PROVIDER',     'Cash held at the payment provider',   'ASSET'),
    ('ESCROW_LIABILITY',     'Funds held in escrow for organizers', 'LIABILITY'),
    ('ORGANIZER_PAYABLE',    'Payable to organizers',               'LIABILITY'),
    ('PLATFORM_FEE_REVENUE', 'Platform commission revenue',         'REVENUE'),
    ('PAYOUT_CLEARING',      'Withdrawals in clearing',             'ASSET')
ON CONFLICT (code) DO NOTHING;

CREATE TABLE IF NOT EXISTS journal_entries (
    id UUID PRIMARY KEY,
    entry_type VARCHAR(50) NOT NULL,
    reference_type VARCHAR(50) NOT NULL,
    reference_id UUID NOT NULL,
    idempotency_key VARCHAR(200) NOT NULL,
    memo TEXT,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_journal_entries_idempotency ON journal_entries(idempotency_key);
CREATE INDEX IF NOT EXISTS idx_journal_entries_reference ON journal_entries(reference_type, reference_id);

CREATE TABLE IF NOT EXISTS journal_lines (
    id UUID PRIMARY KEY,
    entry_id UUID NOT NULL,
    account_code VARCHAR(50) NOT NULL,
    organizer_id UUID,
    debit NUMERIC(19,2) NOT NULL DEFAULT 0,
    credit NUMERIC(19,2) NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_journal_lines_single_side CHECK ((debit = 0) <> (credit = 0))
);
CREATE INDEX IF NOT EXISTS idx_journal_lines_entry ON journal_lines(entry_id);
CREATE INDEX IF NOT EXISTS idx_journal_lines_account ON journal_lines(organizer_id, account_code);

-- Opening balance: carry the pre-ledger counters over. organizer_finance_balances is the only source of
-- truth that predates the ledger, and its invariant is
--     available_balance = total_revenue - (completed withdrawals + in-flight withdrawals)
-- so the cash this platform is holding is exactly what it still owes out: what the organizer can
-- withdraw, plus the withdrawals already reserved and not yet paid. total_revenue is an all-time
-- counter rather than a balance, so it gets no leg of its own, and COMPLETED withdrawals have already
-- left the system, so they do not appear here either.
--
-- The debit is derived from the two credit legs, so the entry balances by construction rather than by
-- hoping the two sides agree. The key 'opening:' || organizer_id makes a replay a no-op.
WITH outstanding AS (
    SELECT b.organizer_id,
           b.available_balance AS payable,
           COALESCE(w.in_flight, 0) AS clearing
    FROM organizer_finance_balances b
    LEFT JOIN (
        SELECT organizer_id, sum(amount) AS in_flight
        FROM withdrawal_requests
        WHERE status IN ('PENDING', 'PROCESSING')
        GROUP BY organizer_id
    ) w ON w.organizer_id = b.organizer_id
    WHERE b.available_balance + COALESCE(w.in_flight, 0) > 0
), posted AS (
    INSERT INTO journal_entries(id, entry_type, reference_type, reference_id, idempotency_key, memo)
    SELECT gen_random_uuid(), 'OPENING_BALANCE', 'ORGANIZER', organizer_id,
           'opening:' || organizer_id, 'Opening balance carried over from the pre-ledger counters'
    FROM outstanding
    ON CONFLICT (idempotency_key) DO NOTHING
    RETURNING id, reference_id
)
INSERT INTO journal_lines(id, entry_id, account_code, organizer_id, debit, credit)
SELECT gen_random_uuid(), p.id, 'CASH_AT_PROVIDER', o.organizer_id, o.payable + o.clearing, 0
FROM posted p JOIN outstanding o ON o.organizer_id = p.reference_id
UNION ALL
SELECT gen_random_uuid(), p.id, 'ORGANIZER_PAYABLE', o.organizer_id, 0, o.payable
FROM posted p JOIN outstanding o ON o.organizer_id = p.reference_id
WHERE o.payable > 0
UNION ALL
SELECT gen_random_uuid(), p.id, 'PAYOUT_CLEARING', o.organizer_id, 0, o.clearing
FROM posted p JOIN outstanding o ON o.organizer_id = p.reference_id
WHERE o.clearing > 0;
