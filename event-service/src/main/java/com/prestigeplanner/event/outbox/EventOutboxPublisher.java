package com.prestigeplanner.event.outbox;

import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.dto.response.*;
import com.prestigeplanner.event.repository.EventRepository;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "prestigeplanner.event.outbox.enabled", havingValue = "true")
public class EventOutboxPublisher {
    private final EventRepository repository;
    private final KafkaTemplate<String, String> kafka;
    private final String notificationCommandsTopic;
    private final String workerId = UUID.randomUUID().toString();

    @Value("${prestigeplanner.event.outbox.max-attempts:10}")
    int maxAttempts;

    @Autowired
    public EventOutboxPublisher(EventRepository repository, KafkaTemplate<String, String> kafka,
                                @Value("${prestigeplanner.event.notification-commands-topic:prestige.notification.commands.v1}") String notificationCommandsTopic) {
        this.repository = repository;
        this.kafka = kafka;
        this.notificationCommandsTopic = notificationCommandsTopic;
    }

    public EventOutboxPublisher(EventRepository repository, KafkaTemplate<String, String> kafka) {
        this(repository, kafka, "prestige.notification.commands.v1");
    }

    @Scheduled(fixedDelayString = "${prestigeplanner.event.outbox.poll-delay-ms:1000}")
    @Transactional
    public void publishBatch() {
        for (Map<String, Object> row : repository.claimOutbox(workerId, 50)) {
            UUID eventId = (UUID) row.get("event_id");
            try {
                kafka.send(
                                String.valueOf(row.get("topic")),
                                String.valueOf(row.get("event_key")),
                                String.valueOf(row.get("payload")))
                        .get(
                                Duration.ofSeconds(10).toMillis(),
                                java.util.concurrent.TimeUnit.MILLISECONDS);
                if ("invitation.created".equals(row.get("event_type"))) {
                    kafka.send(notificationCommandsTopic,
                                    String.valueOf(row.get("event_key")),
                                    String.valueOf(row.get("payload")))
                            .get(Duration.ofSeconds(10).toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
                }
                repository.markOutboxPublished(eventId, workerId);
            } catch (Exception ex) {
                String message =
                        ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                repository.markOutboxFailed(
                        eventId,
                        workerId,
                        message.substring(0, Math.min(2000, message.length())),
                        maxAttempts);
            }
        }
    }
}
