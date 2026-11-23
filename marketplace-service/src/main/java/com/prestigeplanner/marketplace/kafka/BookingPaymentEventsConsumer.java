package com.prestigeplanner.marketplace.kafka;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import com.prestigeplanner.marketplace.service.BookingPaymentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Component
public class BookingPaymentEventsConsumer {
    private static final Logger log = LoggerFactory.getLogger(BookingPaymentEventsConsumer.class);
    private final ObjectMapper json;
    private final ServiceBookingRepository bookings;

    public BookingPaymentEventsConsumer(ObjectMapper json, ServiceBookingRepository bookings) {
        this.json = json;
        this.bookings = bookings;
    }

    @KafkaListener(topics = "${PAYMENT_EVENTS_TOPIC:prestige-planner.payment.events.v1}",
            groupId = "marketplace-service-payments-v1")
    @Transactional
    public void consume(String raw) throws Exception {
        var event = json.readTree(raw);
        String type = event.path("eventType").asText();
        if ("marketplace.booking.settled".equals(type)) {
            var payload = event.path("payload");
            String outcome = payload.path("outcome").asText();
            if (!"SETTLED".equals(outcome) && !"FORFEITED".equals(outcome)) throw new IllegalArgumentException("Kết quả thanh toán không hợp lệ");
            bookings.recordSettlement(payload.path("bookingId").asText(), outcome, payload.path("takenFromTickets").decimalValue().longValueExact(), payload.path("shortfallAmount").decimalValue().longValueExact(), Instant.parse(payload.path("settledAt").asText()));
            return;
        }
        if ("marketplace.booking.refunded".equals(type)) {
            var payload = event.path("payload");
            bookings.recordRefund(payload.path("bookingId").asText(), Instant.parse(payload.path("refundedAt").asText()));
            return;
        }
        if (!"marketplace.payment.succeeded".equals(type) && !"marketplace.payment.failed".equals(type)) return;
        var payload = event.path("payload");
        String bookingId = payload.path("bookingId").asText("");
        String kind = payload.path("kind").asText("");
        if (!"DEPOSIT".equals(kind) && !"SHORTFALL".equals(kind)) return;
        String paymentId = payload.path("paymentId").asText("");
        if (bookingId.isBlank() || !BookingPaymentService.paymentId(bookingId, kind).equals(paymentId)) {
            throw new IllegalArgumentException("Thông tin thanh toán đơn dịch vụ không hợp lệ");
        }
        if ("marketplace.payment.failed".equals(type)) {
            log.info("Thanh toán {} của đơn {} thất bại; nhà tổ chức có thể thử lại", kind, bookingId);
            return;
        }
        Instant paidAt = Instant.parse(payload.path("paidAt").asText());
        if ("DEPOSIT".equals(kind)) {
            int updated = bookings.confirmDeposit(bookingId, paymentId, paidAt);
            if (updated == 0) {
                bookings.recordLateDeposit(bookingId, paymentId, paidAt);
            }
        } else {
            bookings.recordShortfallPaid(bookingId, paymentId, paidAt);
        }
    }
}
