ALTER TABLE registration_items
    ADD COLUMN IF NOT EXISTS seat_keys_json JSONB,
    ADD COLUMN IF NOT EXISTS seat_labels_json JSONB;

