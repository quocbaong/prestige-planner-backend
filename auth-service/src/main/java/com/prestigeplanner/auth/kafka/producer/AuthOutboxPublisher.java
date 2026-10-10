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
import java.util.concurrent.TimeUnit;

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

    /**
     * Field injection on purpose: both public constructors below are already called from Spring
     * and from OutboxPublisherTest, and a retention window belongs in neither signature.
     */
    @Value("${prestigeplanner.auth.outbox.retention-days:30}")
    private long retentionDays = 30;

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
                // Bounded on purpose: auth-service schedules this on a single scheduler thread,
                // so a broker stall that never completes the future would also freeze the purge
                // tick and stop every OTP event behind it.
                kafka.send(targetTopic, event.getAggregateId().toString(), event.getPayload().toString())
                        .get(10, TimeUnit.SECONDS);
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

    /**
     * Deletes published rows once they are past the retention window. The outbox is a delivery
     * mechanism, not an audit log: after a send, the row's remaining content is a payload nobody
     * reads, and for auth.otp.requested that payload used to be a live code. Rows still awaiting a
     * publish are untouched. Hourly by default -- only the fact that the table stops growing
     * forever matters, not the exact moment.
     */
    @Scheduled(fixedDelayString = "${prestigeplanner.auth.outbox.purge-delay-ms:3600000}")
    public void purgePublished() {
        Instant cutoff = Instant.now().minus(Duration.ofDays(retentionDays));
        try {
            int deleted = outbox.deletePublishedBefore(cutoff);
            if (deleted > 0) {
                log.info("Auth outbox purged published rows count={} before={}", deleted, cutoff);
            }
        } catch (Exception e) {
            // Swallowed so one bad tick cannot kill the scheduler; the next tick retries.
            log.error("Auth outbox purge failed before={}", cutoff, e);
        }
    }
}
