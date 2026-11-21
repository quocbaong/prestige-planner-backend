package com.prestigeplanner.order.kafka.consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.order.service.OrderApplicationService;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * event-service announces {@code EventCancelled} when an admin rejects or suspends an event. Nothing
 * listened before, so paid attendees of a cancelled event were owed money with no refund item and their
 * escrow sat HELD forever. A failure is thrown so the message is redelivered; every step it triggers is
 * keyed on the registration, so a redelivery repeats nothing.
 */
@Component
@ConditionalOnProperty(name = "prestigeplanner.order.persistence-enabled", havingValue = "true")
public class EventCancelledListener {
    private final OrderApplicationService orders;
    private final ObjectMapper json;

    public EventCancelledListener(OrderApplicationService orders, ObjectMapper json) {
        this.orders = orders;
        this.json = json;
    }

    @KafkaListener(
            topics = "${prestigeplanner.order.event-events-topic:prestige-planner.event.events.v1}",
            groupId = "${prestigeplanner.order.event-events-group:order-service-events}")
    public void consume(String raw) throws Exception {
        JsonNode envelope = json.readTree(raw);
        if (!"EventCancelled".equals(envelope.path("eventType").asText())) return;
        JsonNode payload = envelope.path("payload");
        orders.cancelForEvent(UUID.fromString(payload.path("eventId").asText()),
                payload.path("reason").asText(null));
    }
}
