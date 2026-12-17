package com.prestigeplanner.payment.provider;

import java.util.UUID;

public record PaymentContext(String purpose, String payeeType, UUID vendorId, String bookingId, String paymentKind) {
    public static final PaymentContext TICKET = new PaymentContext("TICKET_ORDER", "ORGANIZER", null, null, null);
    public boolean isBooking() { return "SERVICE_BOOKING".equals(purpose); }

    public String transactionType() {
        if (!isBooking()) return "TICKET_SALE";
        if ("DEPOSIT".equals(paymentKind)) return "BOOKING_DEPOSIT";
        if ("SHORTFALL".equals(paymentKind)) return "BOOKING_SHORTFALL";
        throw new IllegalArgumentException("Invalid booking payment kind");
    }
}
