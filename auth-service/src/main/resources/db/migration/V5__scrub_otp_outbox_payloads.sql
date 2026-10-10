-- H7: auth-service used to write the plaintext OTP into the auth.otp.requested payload, and
-- AuthOutboxPublisher only ever sets published_at -- rows are never deleted. Every code ever
-- issued is therefore still sitting in this table in the clear. The code is minted in
-- notification-service now, so that key means nothing to anyone: strip it from history too.
UPDATE auth_outbox
   SET payload = payload - 'otp'
 WHERE event_type = 'auth.otp.requested'
   AND payload ? 'otp';
