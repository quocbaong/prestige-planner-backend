ALTER TABLE tickets DROP CONSTRAINT chk_ticket_status;
ALTER TABLE tickets ADD CONSTRAINT chk_ticket_status
    CHECK (status IN ('PENDING','ACTIVE','USED','CANCELLED','REFUNDED'));

-- Previously issued tickets without a QR have never completed checkout.
UPDATE tickets SET status = 'PENDING'
WHERE status = 'ACTIVE' AND NOT EXISTS (SELECT 1 FROM qr_codes q WHERE q.ticket_id = tickets.id);
