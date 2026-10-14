package com.prestigeplanner.event.kafka.producer;

import com.prestigeplanner.event.entity.EventOutboxEvent;
import com.prestigeplanner.event.repository.EventOutboxRepository;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "prestigeplanner.event.outbox.enabled", havingValue = "true")
public class EventOutboxPublisher {
    private final EventOutboxRepository repository;
    private final KafkaTemplate<String, String> kafka;
    private final String notificationCommandsTopic;
    private final String workerId = UUID.randomUUID().toString();

    @Value("${prestigeplanner.event.outbox.max-attempts:10}")
    int maxAttempts = 10;

    @Autowired
    public EventOutboxPublisher(EventOutboxRepository repository, KafkaTemplate<String, String> kafka,
                                @Value("${prestigeplanner.event.notification-commands-topic:prestige.notification.commands.v1}") String notificationCommandsTopic) {
        this.repository = repository;
        this.kafka = kafka;
        this.notificationCommandsTopic = notificationCommandsTopic;
    }

    public EventOutboxPublisher(EventOutboxRepository repository, KafkaTemplate<String, String> kafka) {
        this(repository, kafka, "prestige.notification.commands.v1");
    }

    @Scheduled(fixedDelayString = "${prestigeplanner.event.outbox.poll-delay-ms:1000}")
    public void publishBatch() {
        List<EventOutboxEvent> claimed = repository.claimBatch(
                workerId, maxAttempts, Instant.now().minus(Duration.ofMinutes(5)), 50);
        for (EventOutboxEvent row : claimed) {
            UUID eventId = row.getEventId();
            try {
                kafka.send(
                                row.getTopic(), row.getEventKey(), row.getPayload().toString())
                        .get(
                                Duration.ofSeconds(10).toMillis(),
                                java.util.concurrent.TimeUnit.MILLISECONDS);
                if ("invitation.created".equals(row.getEventType())
                        || "EventApproved".equalsIgnoreCase(row.getEventType())) {
                    kafka.send(notificationCommandsTopic,
                                    row.getEventKey(), row.getPayload().toString())
                            .get(Duration.ofSeconds(10).toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
                }
                repository.markPublished(eventId, workerId);
            } catch (Exception ex) {
                String message =
                        ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                repository.markFailed(eventId, workerId,
                        message.substring(0, Math.min(2000, message.length())), maxAttempts);
            }
        }
    }
}
