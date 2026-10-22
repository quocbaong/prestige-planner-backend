package com.prestigeplanner.order.kafka.consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.order.service.OrderApplicationService;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * The only path that may make a paid registration usable. payment-service publishes this event after
 * its webhook has posted the capture, so the button the attendee presses never moves money and never
 * issues a ticket on its own.
 *
 * <p>Gated on the remote provider: with the in-process mock there is no payment-service and therefore
 * no event to consume, and the persistence tests that exclude Kafka never build a listener container.
 */
@Component
@ConditionalOnProperty(
        name = {"prestigeplanner.order.persistence-enabled", "prestigeplanner.order.payment-remote-enabled"},
        havingValue = "true")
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
        if (!"payment.succeeded".equals(envelope.path("eventType").asText())) return;
        UUID registrationId = UUID.fromString(envelope.path("payload").path("registrationId").asText());
        orders.completeAfterPayment(registrationId);
    }
}
