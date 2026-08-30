package com.prestigeplanner.payment.repository;

import com.prestigeplanner.payment.entity.PaymentAuthorization;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

@Repository
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public interface PaymentAuthorizationRepository extends JpaRepository<PaymentAuthorization, UUID> {
    @Modifying
    @Transactional
    @Query(value = """
            INSERT INTO payment_authorizations(id,registration_id,user_id,event_id,amount,provider,status,payment_url,message)
            VALUES (:id,:registrationId,:userId,:eventId,:amount,:provider,:status,:paymentUrl,:message)
            ON CONFLICT (registration_id) DO UPDATE SET status=excluded.status,payment_url=excluded.payment_url,
            message=excluded.message,updated_at=now()
            """, nativeQuery = true)
    int upsert(@Param("id") UUID id, @Param("registrationId") UUID registrationId,
               @Param("userId") UUID userId, @Param("eventId") UUID eventId,
               @Param("amount") BigDecimal amount, @Param("provider") String provider,
               @Param("status") String status, @Param("paymentUrl") String paymentUrl,
               @Param("message") String message);
}
