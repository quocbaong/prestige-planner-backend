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
    @Test
    void linkRequestNamesEachPaymentPurpose() {
        var client = org.mockito.Mockito.mock(vn.payos.PayOS.class);
        var requests = org.mockito.Mockito.mock(vn.payos.service.blocking.v2.paymentRequests.PaymentRequestsService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(strategy, "payOS", client);
        org.mockito.Mockito.when(client.paymentRequests()).thenReturn(requests);
        org.mockito.Mockito.when(requests.create(org.mockito.ArgumentMatchers.any()))
                .thenReturn(new vn.payos.model.v2.paymentRequests.CreatePaymentLinkResponse());
        var deposit = new PaymentContext("SERVICE_BOOKING", "VENDOR", UUID.randomUUID(), "BKG-1", "DEPOSIT");
        var shortfall = new PaymentContext("SERVICE_BOOKING", "VENDOR", UUID.randomUUID(), "BKG-1", "SHORTFALL");
        for (var context : java.util.List.of(PaymentContext.TICKET, deposit, shortfall))
            strategy.authorize(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                    new java.math.BigDecimal("30000"), "ignored", "1234567890123", context);
        var captured = org.mockito.ArgumentCaptor.forClass(vn.payos.model.v2.paymentRequests.CreatePaymentLinkRequest.class);
        org.mockito.Mockito.verify(requests, org.mockito.Mockito.times(3)).create(captured.capture());
        var links = captured.getAllValues();
        assertThat(links.get(0).getDescription()).isEqualTo("Ticket 1234567890123");
        assertThat(links.get(0).getItems().get(0).getName()).isEqualTo("Ticket");
        assertThat(links.get(1).getDescription()).isEqualTo("Deposit");
        assertThat(links.get(1).getItems().get(0).getName()).isEqualTo("Booking deposit");
        assertThat(links.get(2).getDescription()).isEqualTo("Shortfall");
        assertThat(links.get(2).getItems().get(0).getName()).isEqualTo("Booking shortfall");
    }
}
