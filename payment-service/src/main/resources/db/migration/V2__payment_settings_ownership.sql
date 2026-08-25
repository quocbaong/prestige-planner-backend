INSERT INTO payment_settings(setting_key, setting_value, owner, source_namespace)
VALUES
 ('finance.currency', 'VNĐ - Việt Nam Đồng', 'Payment', 'finance'),
 ('finance.commissionRate', '15', 'Payment', 'finance'),
 ('finance.subscriptionPlan', 'NÂNG CAO', 'Payment', 'finance'),
 ('api.stripeActive', 'false', 'Payment', 'api')
ON CONFLICT (setting_key) DO NOTHING;

CREATE TABLE payment_settings_ownership (
    setting_key VARCHAR(255) PRIMARY KEY,
    owner_service VARCHAR(100) NOT NULL,
    source_table VARCHAR(100) NOT NULL DEFAULT 'legacy settings inventory',
    migration_status VARCHAR(20) NOT NULL DEFAULT 'OWNED',
    confirmed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
INSERT INTO payment_settings_ownership(setting_key, owner_service)
VALUES ('finance.currency','payment-service'),
       ('finance.commissionRate','payment-service'),
       ('finance.subscriptionPlan','payment-service'),
       ('api.stripeActive','payment-service'),
       ('api.sendGridActive','notification-service'),
       ('security.twoFactorEnabled','auth-service'),
       ('security.sessionTimeout','auth-service'),
       ('security.minPasswordLength','auth-service'),
       ('branding.primaryColor','user-service'),
       ('branding.fontFamily','user-service'),
       ('branding.logoUrl','user-service')
ON CONFLICT (setting_key) DO NOTHING;
