package com.prestigeplanner.marketplace.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.kafka.BookingPaymentEventsConsumer;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import com.prestigeplanner.marketplace.service.BookingPaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest
@TestPropertySource(properties = "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect")
class BookingPaymentEventsTest {
    @Autowired private ServiceBookingRepository bookings;
    private BookingPaymentEventsConsumer consumer;
    private static final Instant PAID_AT = Instant.parse("2026-11-23T10:00:00Z");

    @BeforeEach
    void setup() {
        consumer = new BookingPaymentEventsConsumer(new ObjectMapper(), bookings);
        bookings.saveAndFlush(ServiceBooking.builder().id("BKG-2026-001").serviceId("service").serviceName("Service")
                .status("ACCEPTED").depositAmount(300000L).shortfallAmount(50000L)
                .depositPaymentId(BookingPaymentService.paymentId("BKG-2026-001", "DEPOSIT"))
                .shortfallPaymentId(BookingPaymentService.paymentId("BKG-2026-001", "SHORTFALL")).build());
    }

    private String event(String type, String kind, Instant paidAt) {
        return """
                {"eventType":"%s","payload":{"bookingId":"BKG-2026-001","paymentId":"%s",
                "kind":"%s","amount":300000,"provider":"PAYOS","paidAt":"%s"}}
                """.formatted(type, BookingPaymentService.paymentId("BKG-2026-001", kind), kind, paidAt);
    }

    private ServiceBooking booking() { return bookings.findById("BKG-2026-001").orElseThrow(); }

    @Test
    void successStillAppliesAfterAuthorizeTimedOutAndLocalPaymentIdRolledBack() throws Exception {
        var booking = booking();
        booking.setDepositPaymentId(null);
        booking.setShortfallPaymentId(null);
        bookings.saveAndFlush(booking);
        consumer.consume(event("marketplace.payment.succeeded", "DEPOSIT", PAID_AT));
        consumer.consume(event("marketplace.payment.succeeded", "SHORTFALL", PAID_AT));
        assertEquals("CONFIRMED", booking().getStatus());
        assertEquals(PAID_AT, booking().getDepositPaidAt());
        assertEquals(PAID_AT, booking().getShortfallPaidAt());
        assertEquals(BookingPaymentService.paymentId("BKG-2026-001", "DEPOSIT"), booking().getDepositPaymentId());
        assertEquals(BookingPaymentService.paymentId("BKG-2026-001", "SHORTFALL"), booking().getShortfallPaymentId());
    }

    @Test
    void depositSuccessConfirmsOnceAndPreservesOriginalTime() throws Exception {
        consumer.consume(event("marketplace.payment.succeeded", "DEPOSIT", PAID_AT));
        assertEquals("CONFIRMED", booking().getStatus());
        assertEquals(PAID_AT, booking().getDepositPaidAt());
        consumer.consume(event("marketplace.payment.succeeded", "DEPOSIT", PAID_AT.plusSeconds(60)));
        assertEquals("CONFIRMED", booking().getStatus());
        assertEquals(PAID_AT, booking().getDepositPaidAt());
        var booking = booking();
        booking.setStatus("IN_PROGRESS");
        bookings.saveAndFlush(booking);
        consumer.consume(event("marketplace.payment.succeeded", "DEPOSIT", PAID_AT.plusSeconds(120)));
        assertEquals("IN_PROGRESS", booking().getStatus());
        assertEquals(PAID_AT, booking().getDepositPaidAt());
    }

    @Test
    void cancelledBookingRemainsCancelledOnLatePayment() throws Exception {
        var booking = booking();
        for (String by : java.util.List.of("ORGANIZER", "SYSTEM")) {
            booking.setStatus("CANCELLED");
            booking.setCancelledBy(by);
            booking.setDepositPaidAt(null);
            booking.setLateDeposit(null);
            bookings.saveAndFlush(booking);
            consumer.consume(event("marketplace.payment.succeeded", "DEPOSIT", PAID_AT));
            consumer.consume(event("marketplace.payment.succeeded", "DEPOSIT", PAID_AT));
            assertEquals("CANCELLED", booking().getStatus());
            assertEquals(PAID_AT, booking().getDepositPaidAt());
            assertEquals("REFUND", new com.prestigeplanner.marketplace.controller.MarketplaceObligationsController(bookings, "secret").eligibility(booking.getId(), "secret").outcome());
            booking = booking();
        }
    }

    @Test
    void shortfallPaidOnceWithoutChangingBookingStatus() throws Exception {
        var booking = booking();
        booking.setStatus("WORK_ACCEPTED");
        bookings.saveAndFlush(booking);
        consumer.consume(event("marketplace.payment.succeeded", "SHORTFALL", PAID_AT));
        consumer.consume(event("marketplace.payment.succeeded", "SHORTFALL", PAID_AT.plusSeconds(60)));
        assertEquals(PAID_AT, booking().getShortfallPaidAt());
        assertEquals("WORK_ACCEPTED", booking().getStatus());
        assertNull(booking().getDepositPaidAt());
    }

    @Test
    void failedAndTicketEventsDoNotChangeBookingAndCanBeRetried() throws Exception {
        consumer.consume(event("payment.succeeded", "DEPOSIT", PAID_AT));
        consumer.consume(event("payment.failed", "SHORTFALL", PAID_AT));
        consumer.consume(event("marketplace.payment.failed", "DEPOSIT", PAID_AT));
        consumer.consume(event("marketplace.payment.failed", "SHORTFALL", PAID_AT));
        assertEquals("ACCEPTED", booking().getStatus());
        assertNull(booking().getDepositPaidAt());
        assertNull(booking().getShortfallPaidAt());
        consumer.consume(event("marketplace.payment.succeeded", "DEPOSIT", PAID_AT));
        assertEquals("CONFIRMED", booking().getStatus());
    }

    @Test
    void mismatchedPaymentCannotConfirmBooking() {
        String event = event("marketplace.payment.succeeded", "DEPOSIT", PAID_AT)
                .replace(BookingPaymentService.paymentId("BKG-2026-001", "DEPOSIT"), "wrong-payment");
        assertThrows(IllegalArgumentException.class, () -> consumer.consume(event));
        assertEquals("ACCEPTED", booking().getStatus());
    }
    @Test
    void settlementAndRefundAreRecordedOnlyOnce() throws Exception {
        String settled = """
            {"eventType":"marketplace.booking.settled","payload":{"bookingId":"BKG-2026-001","outcome":"SETTLED","takenFromTickets":1200,"shortfallAmount":300,"settledAt":"2026-11-23T10:00:00Z"}}
            """;
        consumer.consume(settled);
        consumer.consume(settled.replace("1200", "9999").replace("10:00:00", "11:00:00"));
        assertEquals(PAID_AT, booking().getSettledAt());
        assertEquals("SETTLED", booking().getSettlementOutcome());
        assertEquals(1200L, booking().getAmountFromTickets());
        assertEquals(300L, booking().getShortfallAmount());
        String refund = """
            {"eventType":"marketplace.booking.refunded","payload":{"bookingId":"BKG-2026-001","refundedAt":"2026-11-23T10:00:00Z"}}
            """;
        consumer.consume(refund); consumer.consume(refund.replace("10:00:00", "11:00:00"));
        assertEquals(PAID_AT, booking().getDepositRefundedAt());
    }
    @Test
    void disputeResolutionUpdatesOnlyDisputedRows() {
        var b = booking(); b.setStatus("DISPUTED"); bookings.saveAndFlush(b);
        assertEquals(1, bookings.resolveDispute(b.getId(), "WORK_ACCEPTED", PAID_AT, "PAY_VENDOR", "approved", "admin", PAID_AT));
        assertEquals(0, bookings.resolveDispute(b.getId(), "REFUNDED", null, "REFUND_ORGANIZER", "retry", "admin", PAID_AT));
        var resolved = booking();
        assertEquals("WORK_ACCEPTED", resolved.getStatus()); assertEquals(PAID_AT, resolved.getWorkAcceptedAt());
        assertFalse(resolved.getAutoAccepted()); assertEquals("PAY_VENDOR", resolved.getDisputeResolution());
        assertEquals("approved", resolved.getDisputeResolutionNote()); assertEquals("admin", resolved.getDisputeResolvedBy());
        assertEquals(PAID_AT, resolved.getDisputeResolvedAt());
        assertEquals(1, bookings.findByDisputeResolvedAtIsNotNullOrderByCreatedAtDesc().size());
        b = booking(); b.setStatus("DISPUTED"); bookings.saveAndFlush(b);
        assertEquals(1, bookings.resolveDispute(b.getId(), "REFUNDED", null, "REFUND_ORGANIZER", "refund", "admin", PAID_AT));
        assertEquals("REFUNDED", booking().getStatus()); assertNull(booking().getWorkAcceptedAt());
    }
}
