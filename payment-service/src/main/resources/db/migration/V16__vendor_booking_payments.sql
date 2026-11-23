ALTER TABLE payment_authorizations ADD COLUMN IF NOT EXISTS purpose VARCHAR(30) NOT NULL DEFAULT 'TICKET_ORDER' CHECK (purpose IN ('TICKET_ORDER', 'SERVICE_BOOKING'));
ALTER TABLE payment_authorizations ADD COLUMN IF NOT EXISTS payee_type VARCHAR(20) NOT NULL DEFAULT 'ORGANIZER' CHECK (payee_type IN ('ORGANIZER', 'VENDOR'));
ALTER TABLE payment_authorizations ADD COLUMN IF NOT EXISTS vendor_id UUID;
ALTER TABLE payment_authorizations ADD COLUMN IF NOT EXISTS booking_id VARCHAR(64);
ALTER TABLE payment_authorizations ADD COLUMN IF NOT EXISTS payment_kind VARCHAR(20) CHECK (payment_kind IN ('DEPOSIT', 'SHORTFALL'));

ALTER TABLE escrow_holds ADD COLUMN IF NOT EXISTS purpose VARCHAR(30) NOT NULL DEFAULT 'TICKET_ORDER' CHECK (purpose IN ('TICKET_ORDER', 'SERVICE_BOOKING'));
ALTER TABLE escrow_holds ADD COLUMN IF NOT EXISTS payee_type VARCHAR(20) NOT NULL DEFAULT 'ORGANIZER' CHECK (payee_type IN ('ORGANIZER', 'VENDOR'));
ALTER TABLE escrow_holds ADD COLUMN IF NOT EXISTS vendor_id UUID;
ALTER TABLE escrow_holds ADD COLUMN IF NOT EXISTS booking_id VARCHAR(64);
ALTER TABLE escrow_holds ADD COLUMN IF NOT EXISTS payment_kind VARCHAR(20) CHECK (payment_kind IN ('DEPOSIT', 'SHORTFALL'));
ALTER TABLE escrow_holds ADD COLUMN IF NOT EXISTS consumed_amount NUMERIC(19,2) NOT NULL DEFAULT 0 CHECK (consumed_amount >= 0 AND fee_amount + net_amount + consumed_amount <= amount);

ALTER TABLE withdrawal_requests ADD COLUMN IF NOT EXISTS payee_type VARCHAR(20) NOT NULL DEFAULT 'ORGANIZER';

INSERT INTO ledger_accounts(code, name, type) VALUES ('VENDOR_PAYABLE', 'Payable to vendors', 'LIABILITY') ON CONFLICT DO NOTHING;

CREATE TABLE IF NOT EXISTS booking_settlements (
    booking_id VARCHAR(64) PRIMARY KEY,
    event_id UUID, organizer_id UUID, vendor_id UUID, outcome VARCHAR(20),
    deposit_amount NUMERIC(19,2), remainder_amount NUMERIC(19,2),
    taken_from_tickets NUMERIC(19,2), shortfall_amount NUMERIC(19,2),
    fee_amount NUMERIC(19,2), net_amount NUMERIC(19,2),
    shortfall_paid_at TIMESTAMPTZ, last_reminded_at TIMESTAMPTZ,
    settled_at TIMESTAMPTZ, created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS vendor_finance_balances (
    vendor_id UUID PRIMARY KEY,
    total_revenue NUMERIC(19,2) NOT NULL DEFAULT 0,
    available_balance NUMERIC(19,2) NOT NULL DEFAULT 0,
    calculated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
