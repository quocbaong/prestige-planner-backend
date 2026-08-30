package com.prestigeplanner.payment.outbox;

import com.prestigeplanner.payment.entity.PaymentOutboxEvent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

@Component
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class PaymentOutboxPublisher {
    private final PaymentOutboxClaimService claims;
    private final com.prestigeplanner.payment.repository.PaymentOutboxRepository repository;
    private final KafkaTemplate<String, String> kafka;
    private final String topic;

    public PaymentOutboxPublisher(PaymentOutboxClaimService claims,
                                  com.prestigeplanner.payment.repository.PaymentOutboxRepository repository,
                                  KafkaTemplate<String, String> kafka,
                                  @Value("${prestigeplanner.payment.notification-commands-topic:prestige.notification.commands.v1}") String topic) {
        this.claims = claims;
        this.repository = repository;
        this.kafka = kafka;
        this.topic = topic;
    }

    @Scheduled(fixedDelayString = "${prestigeplanner.payment.outbox-publisher-delay-ms:1000}")
    public void publishBatch() {
        PaymentOutboxClaimService.ClaimedBatch batch = claims.claim();
        for (PaymentOutboxEvent row : batch.events()) {
            try {
                kafka.send(topic, row.getAggregateId().toString(), row.getPayload().toString())
                        .get(10, TimeUnit.SECONDS);
                repository.markPublished(row.getEventId(), batch.claimId());
            } catch (Exception ex) {
                repository.markFailed(row.getEventId(), batch.claimId(), error(ex), nextAttempt(row.getAttempts()));
            }
        }
    }

    private static Instant nextAttempt(int attempts) {
        long seconds = Math.min(3600L, 1L << Math.min(attempts, 10));
        return Instant.now().plus(Duration.ofSeconds(seconds));
    }

    private static String error(Exception ex) {
        String value = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        return value.substring(0, Math.min(2000, value.length()));
    }

}
