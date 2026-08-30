package com.prestigeplanner.event.kafka.consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.event.repository.EventInboxRepository;
import com.prestigeplanner.event.repository.EventMetricsRepository;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;

@Component
@ConditionalOnProperty(
        name = "prestigeplanner.event.metrics-consumer.enabled",
        havingValue = "true")
public class EventMetricConsumer {
    private static final Map<String, String> COLUMNS =
            Map.of(
                    "EventPageViewed", "page_views",
                    "EventTicketClicked", "ticket_clicks",
                    "OrderCheckoutStarted", "checkout_count",
                    "OrderCompleted", "completed_count",
                    "TicketCheckedIn", "checked_in_count");

    private final EventInboxRepository inbox;
    private final EventMetricsRepository metrics;
    private final ObjectMapper mapper;

    public EventMetricConsumer(EventInboxRepository inbox, EventMetricsRepository metrics, ObjectMapper mapper) {
        this.inbox = inbox;
        this.metrics = metrics;
        this.mapper = mapper;
    }

    @KafkaListener(
            topics = "${prestigeplanner.event.metrics-topic:prestige-planner.analytics.events.v1}",
            groupId = "event-service-metrics-v1")
    @Transactional
    public void consume(String raw) throws Exception {
        JsonNode envelope = mapper.readTree(raw);
        UUID messageId = UUID.fromString(envelope.path("eventId").asText());
        String eventType = envelope.path("eventType").asText();
        String column = COLUMNS.get(eventType);
        if (column == null) return;
        String correlationId = envelope.path("correlationId").asText(messageId.toString());
        if (!inbox.begin(messageId, eventType, correlationId)) return;
        JsonNode payload = envelope.path("payload");
        UUID businessEventId = UUID.fromString(payload.path("eventId").asText());
        metrics.ensure(businessEventId);
        switch (column) {
            case "page_views" -> metrics.incrementPageViews(businessEventId);
            case "ticket_clicks" -> metrics.incrementTicketClicks(businessEventId);
            case "checkout_count" -> metrics.incrementCheckoutCount(businessEventId);
            case "completed_count" -> metrics.incrementCompletedCount(businessEventId);
            case "checked_in_count" -> metrics.incrementCheckedInCount(businessEventId);
            default -> throw new IllegalArgumentException("Unsupported metric column");
        }
    }
}
