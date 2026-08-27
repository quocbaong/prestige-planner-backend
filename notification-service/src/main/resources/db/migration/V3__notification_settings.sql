CREATE TABLE notification_settings (
  setting_key VARCHAR(200) PRIMARY KEY,
  setting_value TEXT NOT NULL,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_by UUID,
  CONSTRAINT ck_notification_setting_namespace
    CHECK (setting_key = 'api.sendGridActive')
);
