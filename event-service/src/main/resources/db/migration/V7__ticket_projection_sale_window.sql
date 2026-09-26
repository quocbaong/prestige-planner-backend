-- Carry the ticket sale window into the event-service projection.
--
-- ticket-service has always published saleStartDate/saleEndDate, but the projection had no
-- columns for them and the read mapper never set them. The attendee UI reads the sale window
-- off this projection (bookingAvailability() in src/lib/booking.js), so a ticket whose sale
-- has not opened yet looked bookable - the same silent field drop as isActive/active.
--
-- Existing rows stay NULL and self-heal on the next live catalog read, which replaces the
-- whole projection for the event.
ALTER TABLE event_ticket_type_projection
    ADD COLUMN sale_start_date TIMESTAMPTZ,
    ADD COLUMN sale_end_date TIMESTAMPTZ;
