CREATE TABLE auth_security_settings (
  setting_key VARCHAR(200) PRIMARY KEY,
  setting_value TEXT NOT NULL,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_by UUID
);

ALTER TABLE auth_security_settings
  ADD CONSTRAINT ck_auth_security_setting_namespace
  CHECK (setting_key IN (
    'security.twoFactorEnabled',
    'security.sessionTimeout',
    'security.minPasswordLength'
  ));
