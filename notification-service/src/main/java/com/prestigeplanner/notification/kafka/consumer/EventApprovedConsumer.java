package com.prestigeplanner.notification.kafka.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.notification.kafka.event.NotificationCommand;
import com.prestigeplanner.notification.service.NotificationEventService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.util.Locale;

@Slf4j
@Component
public class EventApprovedConsumer {
    private final ObjectMapper json;
    private final NotificationEventService events;

    public EventApprovedConsumer(ObjectMapper json, NotificationEventService events) {
        this.json = json;
        this.events = events;
    }

    @KafkaListener(
            topics = "${prestigeplanner.notification.event-events-topic:prestige-planner.event.events.v1}",
            groupId = "${prestigeplanner.notification.event-approved-group:notification-service-event-approved}",
            containerFactory = "notificationKafkaListenerContainerFactory")
    public void onMessage(String raw, Acknowledgment acknowledgment) throws Exception {
        try {
            NotificationCommand command = json.readValue(raw, NotificationCommand.class);
            if (command.eventId() != null && command.eventType() != null) {
                String type = command.eventType().toLowerCase(Locale.ROOT);
                if (type.equals("eventapproved") || type.equals("event.approved") || type.equals("eventapprovedevent")) {
                    command.typedPayload(json);
                    events.accept(command.toRequest());
                }
            }
        } catch (Exception ex) {
            log.error("Failed to process event-approved Kafka message: {}", ex.getMessage(), ex);
            throw ex;
        } finally {
            if (acknowledgment != null) {
                acknowledgment.acknowledge();
            }
        }
    }
}
