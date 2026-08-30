package com.prestigeplanner.notification.kafka.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.notification.kafka.event.NotificationCommand;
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
        NotificationCommand command = json.readValue(raw, NotificationCommand.class);
        if (command.eventId() == null || command.eventType() == null) {
            throw new IllegalArgumentException("Notification command requires eventId and eventType");
        }
        command.typedPayload(json);
        // accept() owns the transaction: inbox first, then notification/email side effects.
        events.accept(command.toRequest());
        // Acknowledge only after accept() returns, i.e. after its DB transaction committed.
        acknowledgment.acknowledge();
    }
}
