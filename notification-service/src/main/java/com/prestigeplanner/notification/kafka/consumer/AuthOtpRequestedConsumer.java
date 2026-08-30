package com.prestigeplanner.notification.kafka.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.notification.kafka.event.NotificationCommand;
import com.prestigeplanner.notification.service.NotificationEventService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Set;

@Slf4j
@Component
@ConditionalOnProperty(name = "prestigeplanner.notification.legacy-domain-topic-consumer-enabled", havingValue = "true")
public class AuthOtpRequestedConsumer {
    private static final Set<String> SUPPORTED_TYPES = Set.of(
            "auth.otp.requested",
            "registration.confirmed",
            "invitation.created",
            "withdrawal.processed");
    private final ObjectMapper json;
    private final NotificationEventService events;

    public AuthOtpRequestedConsumer(ObjectMapper json, NotificationEventService events) {
        this.json = json;
        this.events = events;
    }

    @KafkaListener(
            topics = {
                    "${prestigeplanner.notification.auth-events-topic}",
                    "${prestigeplanner.notification.order-events-topic}",
                    "${prestigeplanner.notification.event-events-topic}",
                    "${prestigeplanner.notification.payment-events-topic}"
            },
            groupId = "${prestigeplanner.notification.events-group:notification-service-events}")
    public void onMessage(String raw) {
        try {
            NotificationCommand command = json.readValue(raw, NotificationCommand.class);
            String eventType = command.eventType() == null
                    ? ""
                    : command.eventType().toLowerCase(Locale.ROOT);
            if (!SUPPORTED_TYPES.contains(eventType)) return;
            command.typedPayload(json);
            events.accept(command.toRequest());
        } catch (Exception ex) {
            log.error("Invalid auth event payload; Kafka will retry it", ex);
            throw new IllegalArgumentException("Invalid auth event payload", ex);
        }
    }
}
