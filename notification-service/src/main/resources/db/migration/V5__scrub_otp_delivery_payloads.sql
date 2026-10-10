-- H7: the plaintext OTP used to be archived in email_deliveries.payload. EmailDeliveryService now
-- redacts the key on the way to SENT/FAILED, but that only covers deliveries queued after the
-- redaction shipped -- rows written before it keep a readable code in notification_db forever.
--
-- No status filter, deliberately. This runs at startup, before the service queues anything, so every
-- row here is historical by definition, and `status` is only ever written, never read back (nothing
-- retries a PENDING delivery). A leftover PENDING row therefore has no consumer left for its
-- plaintext, while SENT/FAILED rows are the backlog the runtime redaction already covers going
-- forward. Scrubbing all of them clears the whole backlog in one pass.
UPDATE email_deliveries
SET payload = payload - 'otp'
WHERE payload ? 'otp';
