CREATE TABLE payment_authorizations (
    id UUID PRIMARY KEY,
    registration_id UUID NOT NULL,
    user_id UUID,
    event_id UUID,
    amount NUMERIC(19,2) NOT NULL,
    currency VARCHAR(3) NOT NULL DEFAULT 'VND',
    provider VARCHAR(50) NOT NULL,
    status VARCHAR(20) NOT NULL,
    payment_url VARCHAR(1000),
    message VARCHAR(500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uq_payment_authorizations_registration ON payment_authorizations(registration_id);

CREATE TABLE transactions (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    organizer_id UUID,
    event_id UUID,
    event_title VARCHAR(500),
    user_name VARCHAR(200),
    user_email VARCHAR(255),
    registration_id UUID UNIQUE,
    type VARCHAR(30) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    amount NUMERIC(19,2) NOT NULL,
    fee NUMERIC(19,2) NOT NULL DEFAULT 0,
    payment_method VARCHAR(50),
    currency VARCHAR(3) NOT NULL DEFAULT 'VND',
    description VARCHAR(500),
    metadata JSONB,
    reference VARCHAR(200),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_payment_transactions_organizer_created ON transactions(organizer_id, created_at DESC);
CREATE INDEX idx_payment_transactions_event_created ON transactions(event_id, created_at DESC);
CREATE INDEX idx_payment_transactions_status_type ON transactions(status, type);

CREATE TABLE withdrawal_requests (
    id UUID PRIMARY KEY,
    organizer_id UUID NOT NULL,
    amount NUMERIC(19,2) NOT NULL,
    bank_account VARCHAR(30) NOT NULL,
    bank_name VARCHAR(100) NOT NULL,
    account_owner VARCHAR(200) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    note TEXT,
    admin_note TEXT,
    processed_by UUID,
    requested_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    processed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_payment_withdrawals_organizer_created ON withdrawal_requests(organizer_id, created_at DESC);
CREATE INDEX idx_payment_withdrawals_status ON withdrawal_requests(status);

CREATE TABLE organizer_finance_balances (
    organizer_id UUID PRIMARY KEY,
    total_revenue NUMERIC(19,2) NOT NULL DEFAULT 0,
    available_balance NUMERIC(19,2) NOT NULL DEFAULT 0,
    source_total_revenue NUMERIC(19,2),
    source_available_balance NUMERIC(19,2),
    calculated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    backfilled_at TIMESTAMPTZ
);

CREATE TABLE payment_settings (
    setting_key VARCHAR(255) PRIMARY KEY,
    setting_value VARCHAR(1000),
    owner VARCHAR(100) NOT NULL DEFAULT 'Payment',
    source_namespace VARCHAR(100),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE payment_migration_checkpoints (
    checkpoint_key VARCHAR(100) PRIMARY KEY,
    source_count BIGINT NOT NULL,
    destination_count BIGINT NOT NULL,
    source_checksum VARCHAR(64) NOT NULL,
    destination_checksum VARCHAR(64) NOT NULL,
    source_total NUMERIC(19,2) NOT NULL DEFAULT 0,
    destination_total NUMERIC(19,2) NOT NULL DEFAULT 0,
    status VARCHAR(20) NOT NULL,
    captured_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE payment_reconciliation_manifest (
    id UUID PRIMARY KEY,
    checkpoint_key VARCHAR(100) NOT NULL,
    source_system VARCHAR(100) NOT NULL,
    source_count BIGINT NOT NULL,
    destination_count BIGINT NOT NULL,
    source_checksum VARCHAR(64) NOT NULL,
    destination_checksum VARCHAR(64) NOT NULL,
    source_total NUMERIC(19,2) NOT NULL DEFAULT 0,
    destination_total NUMERIC(19,2) NOT NULL DEFAULT 0,
    status VARCHAR(20) NOT NULL,
    notes TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_payment_manifest_checkpoint ON payment_reconciliation_manifest(checkpoint_key, created_at DESC);
