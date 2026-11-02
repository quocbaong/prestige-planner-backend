-- The hosted checkout page is being replaced by the platform's own checkout page. These are the
-- bank-transfer instructions PayOS returns when it creates the link: the VietQR payload, the receiving
-- account and the transfer description. They are persisted because a reload asks for the same live link
-- again, and PayOS's lookup endpoint does not return the QR/account block.
ALTER TABLE payment_authorizations
    ADD COLUMN IF NOT EXISTS qr_code TEXT;
ALTER TABLE payment_authorizations
    ADD COLUMN IF NOT EXISTS account_number VARCHAR(64);
ALTER TABLE payment_authorizations
    ADD COLUMN IF NOT EXISTS account_name VARCHAR(255);
ALTER TABLE payment_authorizations
    ADD COLUMN IF NOT EXISTS bank_bin VARCHAR(32);
ALTER TABLE payment_authorizations
    ADD COLUMN IF NOT EXISTS payment_description VARCHAR(255);
ALTER TABLE payment_authorizations
    ADD COLUMN IF NOT EXISTS payment_expires_at TIMESTAMPTZ;
