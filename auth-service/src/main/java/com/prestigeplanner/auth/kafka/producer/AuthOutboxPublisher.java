package com.prestigeplanner.auth.kafka.producer;

import com.prestigeplanner.auth.entity.AuthOutboxEvent;
import com.prestigeplanner.auth.repository.AuthOutboxRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Component
@Slf4j
public class AuthOutboxPublisher {
    private final AuthOutboxRepository outbox;
    private final KafkaTemplate<String, String> kafka;
    private final String topic;
    private final String notificationCommandsTopic;
    private final int batchSize;
    private final int maxAttempts;
    private final Duration claimStaleAfter;
    private final String publisherId;

    @Autowired
    public AuthOutboxPublisher(
            AuthOutboxRepository outbox,
            KafkaTemplate<String, String> kafka,
            @Value("${prestigeplanner.auth.events-topic}") String topic,
            @Value("${prestigeplanner.auth.notification-commands-topic:prestige.notification.commands.v1}") String notificationCommandsTopic,
            @Value("${prestigeplanner.auth.outbox.batch-size:50}") int batchSize,
            @Value("${prestigeplanner.auth.outbox.max-attempts:10}") int maxAttempts,
            @Value("${prestigeplanner.auth.outbox.claim-stale-after-ms:300000}") long claimStaleAfterMs,
            @Value("${prestigeplanner.auth.outbox.publisher-id:auth-outbox-publisher}") String publisherId) {
        this(outbox, kafka, topic, notificationCommandsTopic, batchSize, maxAttempts,
                Duration.ofMillis(claimStaleAfterMs), publisherId + "-" + UUID.randomUUID());
    }

    public AuthOutboxPublisher(
            AuthOutboxRepository outbox,
            KafkaTemplate<String, String> kafka,
            String topic,
            String notificationCommandsTopic,
            int batchSize,
            int maxAttempts,
            Duration claimStaleAfter,
            String publisherId) {
        this.outbox = outbox;
        this.kafka = kafka;
        this.topic = topic;
        this.notificationCommandsTopic = notificationCommandsTopic;
        this.batchSize = batchSize;
        this.maxAttempts = maxAttempts;
        this.claimStaleAfter = claimStaleAfter;
        this.publisherId = publisherId;
    }

    @Scheduled(fixedDelayString = "${prestigeplanner.auth.outbox-delay-ms:1000}")
    public void publish() {
        var events = outbox.claimBatch(
                publisherId,
                maxAttempts,
                Instant.now().minus(claimStaleAfter),
                batchSize);
        for (AuthOutboxEvent event : events) {
            try {
                String targetTopic = "auth.otp.requested".equals(event.getEventType())
                        ? notificationCommandsTopic
                        : topic;
                kafka.send(targetTopic, event.getAggregateId().toString(), event.getPayload().toString()).get();
                int updated = outbox.markPublished(event.getEventId(), publisherId);
                if (updated == 0) {
                    // A stale-claim recovery may have transferred ownership. The
                    // successful send remains at-least-once and will be retried.
                    log.warn("Auth outbox publish acknowledgement lost eventId={}", event.getEventId());
                }
            } catch (Exception e) {
                String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                message = message.substring(0, Math.min(2000, message.length()));
                int updated = outbox.recordFailure(event.getEventId(), publisherId, message);
                if (updated == 0) {
                    log.warn("Auth outbox failure ownership lost eventId={}", event.getEventId());
                } else {
                    log.error("Auth outbox publish failed eventId={} error={}", event.getEventId(), message);
                }
            }
        }
    }
}
