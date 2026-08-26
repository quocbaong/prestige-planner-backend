package com.prestigeplanner.payment.repository;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class PaymentOutboxRepository {
    private final JdbcTemplate db;

    public PaymentOutboxRepository(JdbcTemplate db) {
        this.db = db;
    }

    public void append(UUID eventId, String eventType, UUID aggregateId, String payload) {
        db.update("""
                INSERT INTO payment_outbox(event_id,event_type,aggregate_id,payload)
                VALUES (?,?,?,?::jsonb)
                ON CONFLICT (event_id) DO NOTHING
                """, eventId, eventType, aggregateId, payload);
    }
}
