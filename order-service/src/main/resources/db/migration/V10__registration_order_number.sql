ALTER TABLE registrations ADD COLUMN IF NOT EXISTS order_number VARCHAR(50);
CREATE UNIQUE INDEX IF NOT EXISTS idx_registrations_order_number ON registrations(order_number);
