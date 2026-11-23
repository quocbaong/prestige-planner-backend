package com.prestigeplanner.payment.provider;

import java.util.UUID;

public record PaymentContext(String purpose, String payeeType, UUID vendorId, String bookingId, String paymentKind) {
    public static final PaymentContext TICKET = new PaymentContext("TICKET_ORDER", "ORGANIZER", null, null, null);
    public boolean isBooking() { return "SERVICE_BOOKING".equals(purpose); }
}
