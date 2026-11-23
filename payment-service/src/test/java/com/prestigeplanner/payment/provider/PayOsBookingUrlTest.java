package com.prestigeplanner.payment.provider;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;

class PayOsBookingUrlTest {
    private final PayOsPaymentStrategy strategy = new PayOsPaymentStrategy(
            "client", "api", "checksum", "https://tickets.test/result?status=success&keep=%2F",
            "https://tickets.test/result?status=cancel&keep=%2F", 604800, 30, new ObjectMapper(),
            "https://bookings.test/result?status=success", "https://bookings.test/result?status=cancel");

    @Test
    void bookingUrlsUseDedicatedSettingsAndEncodeStringBookingId() {
        var context = new PaymentContext("SERVICE_BOOKING", "VENDOR", UUID.randomUUID(), "BKG /?&=", "DEPOSIT");
        assertThat(strategy.redirectUrl(false, UUID.randomUUID(), UUID.randomUUID(), context))
                .isEqualTo("https://bookings.test/result?status=success&bookingId=BKG+%2F%3F%26%3D");
        assertThat(strategy.redirectUrl(true, UUID.randomUUID(), UUID.randomUUID(), context))
                .isEqualTo("https://bookings.test/result?status=cancel&bookingId=BKG+%2F%3F%26%3D");
    }

    @Test
    void ticketUrlsPreserveExistingReturnAndCancelBehaviorByteForByte() {
        UUID registration = UUID.randomUUID(), event = UUID.randomUUID();
        assertThat(strategy.redirectUrl(false, registration, event, PaymentContext.TICKET))
                .isEqualTo("https://tickets.test/result?status=success&keep=%2F&registrationId=" + registration + "&eventId=" + event);
        assertThat(strategy.redirectUrl(true, registration, event, PaymentContext.TICKET))
                .isEqualTo("https://tickets.test/result?status=cancel&keep=%2F&registrationId=" + registration + "&eventId=" + event);
    }
}
