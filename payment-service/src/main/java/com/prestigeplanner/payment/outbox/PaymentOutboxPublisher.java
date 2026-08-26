package com.prestigeplanner.payment.outbox;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class PaymentOutboxPublisher {
    private final JdbcTemplate db;
    private final KafkaTemplate<String, String> kafka;
    private final String topic;

    public PaymentOutboxPublisher(JdbcTemplate db, KafkaTemplate<String, String> kafka,
                                  @Value("${prestigeplanner.payment.notification-commands-topic:prestige.notification.commands.v1}") String topic) {
        this.db = db;
        this.kafka = kafka;
        this.topic = topic;
    }

    @Scheduled(fixedDelayString = "${prestigeplanner.payment.outbox-publisher-delay-ms:1000}")
    public void publishBatch() {
        List<OutboxRow> rows = db.query("""
                SELECT event_id,event_type,aggregate_id,payload::text
                FROM payment_outbox
                WHERE published_at IS NULL
                ORDER BY occurred_at
                LIMIT 50
                """, (rs, row) -> new OutboxRow(
                rs.getObject("event_id", UUID.class), rs.getString("event_type"),
                rs.getObject("aggregate_id", UUID.class), rs.getString("payload")));
        for (OutboxRow row : rows) {
            try {
                kafka.send(topic, row.aggregateId().toString(), row.payload())
                        .get(10, TimeUnit.SECONDS);
                db.update("UPDATE payment_outbox SET published_at=now(),attempts=attempts+1,last_error=NULL WHERE event_id=? AND published_at IS NULL", row.eventId());
            } catch (Exception ex) {
                db.update("UPDATE payment_outbox SET attempts=attempts+1,last_error=? WHERE event_id=?", error(ex), row.eventId());
            }
        }
    }

    private static String error(Exception ex) {
        String value = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        return value.substring(0, Math.min(2000, value.length()));
    }

    private record OutboxRow(UUID eventId, String eventType, UUID aggregateId, String payload) { }
}
