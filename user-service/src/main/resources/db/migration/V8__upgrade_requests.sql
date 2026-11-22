CREATE TABLE upgrade_requests (
    id UUID PRIMARY KEY, user_id UUID NOT NULL,
    target_role VARCHAR(20) NOT NULL CHECK (target_role IN ('ORGANIZER', 'VENDOR')),
    entity_type VARCHAR(20) NOT NULL CHECK (entity_type IN ('BUSINESS', 'HOUSEHOLD', 'INDIVIDUAL')),
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'APPROVING', 'APPROVED', 'REJECTED', 'WITHDRAWN')),
    legal_name VARCHAR(200) NOT NULL, tax_code VARCHAR(20), representative_name VARCHAR(200),
    phone VARCHAR(20) NOT NULL, address TEXT NOT NULL, portfolio_url VARCHAR(500), capability TEXT,
    bank_name VARCHAR(100) NOT NULL, bank_account_number VARCHAR(30) NOT NULL, bank_account_name VARCHAR(200) NOT NULL,
    document_key VARCHAR(300) NOT NULL, document_name VARCHAR(255) NOT NULL,
    document_content_type VARCHAR(100) NOT NULL, document_size BIGINT NOT NULL,
    admin_note TEXT, reviewed_by UUID, reviewed_at TIMESTAMPTZ, withdrawn_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(), updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uq_upgrade_requests_pending_user ON upgrade_requests (user_id) WHERE status IN ('PENDING', 'APPROVING');
CREATE INDEX idx_upgrade_requests_status_created ON upgrade_requests (status, created_at);

CREATE TABLE vendor_profiles (
    id UUID PRIMARY KEY, user_id UUID NOT NULL UNIQUE, business_name VARCHAR(200), tax_code VARCHAR(20),
    representative VARCHAR(200), phone VARCHAR(20), address TEXT, bank_name VARCHAR(100),
    bank_account VARCHAR(30), bank_owner VARCHAR(200), is_verified BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(), updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE role_revocation_requests (
    id UUID PRIMARY KEY, user_id UUID NOT NULL,
    "current_role" VARCHAR(20) NOT NULL CHECK ("current_role" IN ('ORGANIZER', 'VENDOR')),
    reason TEXT NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'APPROVING', 'APPROVED', 'REJECTED', 'WITHDRAWN')),
    admin_note TEXT, reviewed_by UUID, reviewed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(), updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uq_role_revocation_requests_pending_user ON role_revocation_requests (user_id) WHERE status IN ('PENDING', 'APPROVING');
