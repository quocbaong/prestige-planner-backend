ALTER TABLE withdrawal_requests ADD COLUMN IF NOT EXISTS processing_by UUID;
ALTER TABLE withdrawal_requests ADD COLUMN IF NOT EXISTS processing_started_at TIMESTAMPTZ;
ALTER TABLE withdrawal_requests ADD COLUMN IF NOT EXISTS transfer_reference VARCHAR(200);
ALTER TABLE withdrawal_requests ADD COLUMN IF NOT EXISTS paid_at TIMESTAMPTZ;
