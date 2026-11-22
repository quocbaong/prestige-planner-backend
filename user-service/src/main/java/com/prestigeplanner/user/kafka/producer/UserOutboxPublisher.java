package com.prestigeplanner.user.kafka.producer;

import com.prestigeplanner.user.entity.UserOutboxEvent;
import com.prestigeplanner.user.repository.UserOutboxRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
@Slf4j
public class UserOutboxPublisher {
    private final UserOutboxRepository outbox;
    private final KafkaTemplate<String, String> kafka;
    private final String topic;
    private final int batchSize;
    private final int maxAttempts;
    private final long staleMs;
    private final String publisherId;
    private final long retentionDays;

    public UserOutboxPublisher(UserOutboxRepository outbox, KafkaTemplate<String, String> kafka,
            @Value("${prestigeplanner.user.notification-commands-topic:prestige.notification.commands.v1}") String topic,
            @Value("${prestigeplanner.user.outbox.batch-size:50}") int batchSize,
            @Value("${prestigeplanner.user.outbox.max-attempts:10}") int maxAttempts,
            @Value("${prestigeplanner.user.outbox.claim-stale-after-ms:300000}") long staleMs,
            @Value("${prestigeplanner.user.outbox.publisher-id:user-outbox-publisher}") String publisherId,
            @Value("${prestigeplanner.user.outbox.retention-days:30}") long retentionDays) {
        this.outbox = outbox;
        this.kafka = kafka;
        this.topic = topic;
        this.batchSize = batchSize;
        this.maxAttempts = maxAttempts;
        this.staleMs = staleMs;
        this.publisherId = publisherId + "-" + UUID.randomUUID();
        this.retentionDays = retentionDays;
    }

    @Scheduled(fixedDelayString = "${prestigeplanner.user.outbox-delay-ms:1000}")
    public void publish() {
        for (UserOutboxEvent event : outbox.claimBatch(publisherId, maxAttempts,
                Instant.now().minusMillis(staleMs), batchSize)) {
            try {
                kafka.send(topic, event.getAggregateId().toString(), event.getPayload().toString())
                        .get(10, TimeUnit.SECONDS);
                if (outbox.markPublished(event.getEventId(), publisherId) == 0) {
                    log.warn("User outbox publish acknowledgement lost eventId={}", event.getEventId());
                }
            } catch (Exception e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                message = message.substring(0, Math.min(2000, message.length()));
                if (outbox.recordFailure(event.getEventId(), publisherId, message) == 0) {
                    log.warn("User outbox failure ownership lost eventId={}", event.getEventId());
                } else {
                    log.error("User outbox publish failed eventId={} error={}", event.getEventId(), message);
                }
                if (e instanceof InterruptedException) return;
            }
        }
    }

    @Scheduled(fixedDelayString = "${prestigeplanner.user.outbox.purge-delay-ms:3600000}")
    public void purgePublished() {
        try {
            outbox.deletePublishedBefore(Instant.now().minus(Duration.ofDays(retentionDays)));
        } catch (Exception e) {
            log.error("User outbox purge failed", e);
        }
    }
}
