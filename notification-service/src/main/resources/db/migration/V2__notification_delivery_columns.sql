-- The source tables are copied by the one-time notification migration utility.
-- This migration only adds the source event marker used for idempotent runtime writes.
ALTER TABLE notifications ADD COLUMN IF NOT EXISTS source_event_id UUID;
