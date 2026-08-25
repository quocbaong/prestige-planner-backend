package com.prestigeplanner.payment.repository;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.UUID;

@Repository
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class PaymentAuthorizationRepository {
    private final JdbcTemplate db;

    public PaymentAuthorizationRepository(JdbcTemplate db) {
        this.db = db;
    }

    public void save(UUID id, UUID registrationId, UUID userId, UUID eventId,
                     BigDecimal amount, String provider, String status,
                     String paymentUrl, String message) {
        db.update("""
                INSERT INTO payment_authorizations(id,registration_id,user_id,event_id,amount,provider,status,payment_url,message)
                VALUES (?,?,?,?,?,?,?,?,?)
                ON CONFLICT (registration_id) DO UPDATE SET status=excluded.status,payment_url=excluded.payment_url,
                message=excluded.message,updated_at=now()
                """, id, registrationId, userId, eventId, amount, provider, status, paymentUrl, message);
    }
}
