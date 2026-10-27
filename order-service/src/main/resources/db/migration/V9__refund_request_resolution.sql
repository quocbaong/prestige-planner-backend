ALTER TABLE refund_requests ADD COLUMN IF NOT EXISTS resolved_by UUID;
ALTER TABLE refund_requests ADD COLUMN IF NOT EXISTS resolution_note VARCHAR(1000);
