package com.prestigeplanner.notification.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.notification.dto.InternalEventRequest;
import com.prestigeplanner.notification.service.NotificationEventService;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

@Component
public class NotificationCommandConsumer {
    private final ObjectMapper json;
    private final NotificationEventService events;

    public NotificationCommandConsumer(ObjectMapper json, NotificationEventService events) {
        this.json = json;
        this.events = events;
    }

    @KafkaListener(
            topics = "${prestigeplanner.notification.commands-topic:prestige.notification.commands.v1}",
            groupId = "${prestigeplanner.notification.commands-group:notification-service-commands-v1}",
            containerFactory = "notificationKafkaListenerContainerFactory")
    public void onMessage(String raw, Acknowledgment acknowledgment) throws Exception {
        JsonNode root = json.readTree(raw);
        if (root == null || !root.hasNonNull("eventId") || !root.hasNonNull("eventType")) {
            throw new IllegalArgumentException("Notification command requires eventId and eventType");
        }
        // accept() owns the transaction: inbox first, then notification/email side effects.
        events.accept(json.treeToValue(root, InternalEventRequest.class));
        // Acknowledge only after accept() returns, i.e. after its DB transaction committed.
        acknowledgment.acknowledge();
    }
}
