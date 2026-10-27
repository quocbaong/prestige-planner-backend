package com.prestigeplanner.order.kafka.consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.order.service.OrderApplicationService;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * The only path that may make a paid registration usable, and the path that turns money found after
 * cancellation into a refund work item. payment-service publishes {@code payment.succeeded} after its
 * webhook has posted the capture, so the button the attendee presses never moves money and never issues
 * a ticket on its own.
 *
 * <p>{@code payment.refund-required} is the narrower terminal-row case: money exists, but the payment
 * could not be posted as a ticket sale (wrong amount or no transaction row). It must create a refund
 * work item and must never confirm the booking.
 *
 * <p>{@code payment.failed} closes the other half of the lifecycle: a signed failed attempt releases
 * the pending registration and its ticket hold instead of leaving both to the 30-minute cleanup timer.
 *
 * <p>Gated on persistence because a registration must exist before an event can complete it; the tests
 * that exclude Kafka never build a listener container.
 */
@Component
@ConditionalOnProperty(name = "prestigeplanner.order.persistence-enabled", havingValue = "true")
public class PaymentSucceededListener {
    private final OrderApplicationService orders;
    private final ObjectMapper json;

    public PaymentSucceededListener(OrderApplicationService orders, ObjectMapper json) {
        this.orders = orders;
        this.json = json;
    }

    @KafkaListener(
            topics = "${prestigeplanner.order.payment-events-topic:prestige-planner.payment.events.v1}",
            groupId = "${prestigeplanner.order.payment-events-group:order-service-payments}")
    public void consume(String raw) throws Exception {
        JsonNode envelope = json.readTree(raw);
        String eventType = envelope.path("eventType").asText();
        if (!"payment.succeeded".equals(eventType) && !"payment.refund-required".equals(eventType)
                && !"payment.failed".equals(eventType)) return;
        JsonNode payload = envelope.path("payload");
        UUID registrationId = UUID.fromString(payload.path("registrationId").asText());
        if ("payment.succeeded".equals(eventType)) {
            orders.completeAfterPayment(registrationId);
            return;
        }
        if ("payment.failed".equals(eventType)) {
            orders.cancelAfterPaymentFailure(registrationId);
            return;
        }
        BigDecimal amount = payload.hasNonNull("amount")
                ? new BigDecimal(payload.path("amount").asText()) : null;
        String reason = payload.path("reason").asText("Payment received after the registration was cancelled");
        orders.refundAfterPayment(registrationId, amount, reason);
    }
}
