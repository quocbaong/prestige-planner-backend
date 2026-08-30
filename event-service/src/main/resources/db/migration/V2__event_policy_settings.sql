INSERT INTO event_settings(setting_key,setting_value,value_type)
VALUES
 ('event.defaultTimezone','UTC','string'),
 ('event.registrationDeadlinePolicy','OPTIONAL','string'),
 ('event.approvalRequired','true','boolean'),
 ('event.salesPauseAllowed','true','boolean'),
 ('event.maxAttendeesPolicy','OPTIONAL','string')
ON CONFLICT(setting_key) DO NOTHING;
