CREATE INDEX IF NOT EXISTS idx_payment_authorizations_event_registration
    ON payment_authorizations(event_id, registration_id);
