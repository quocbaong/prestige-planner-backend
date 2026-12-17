-- Include pending links so a later webhook captures the correct payment type.
UPDATE transactions AS t
SET type = CASE a.payment_kind
    WHEN 'DEPOSIT' THEN 'BOOKING_DEPOSIT'
    WHEN 'SHORTFALL' THEN 'BOOKING_SHORTFALL'
END
FROM payment_authorizations AS a
WHERE t.registration_id = a.registration_id
  AND t.type = 'TICKET_SALE'
  AND a.purpose = 'SERVICE_BOOKING'
  AND a.payment_kind IN ('DEPOSIT', 'SHORTFALL');
