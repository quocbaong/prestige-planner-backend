CREATE TABLE branding_settings (
  setting_key VARCHAR(200) PRIMARY KEY,
  setting_value TEXT NOT NULL,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_by UUID
);

ALTER TABLE branding_settings
  ADD CONSTRAINT ck_branding_setting_namespace
  CHECK (setting_key IN (
    'branding.primaryColor',
    'branding.fontFamily',
    'branding.logoUrl'
  ));
