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
import java.util.Optional;
import java.util.UUID;

@Repository
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public interface PaymentAuthorizationRepository extends JpaRepository<PaymentAuthorization, UUID> {
    /**
     * The gateway's id for the payment travels with the row because the webhook can only carry that: it
     * has no registration id to send back. It is written by both branches -- a retried authorisation must
     * leave the row pointing at the link that is actually live.
     */
    @Modifying
    @Transactional
    @Query(value = """
            INSERT INTO payment_authorizations(id,registration_id,user_id,event_id,amount,provider,status,payment_url,message,provider_order_code)
            VALUES (:id,:registrationId,:userId,:eventId,:amount,:provider,:status,:paymentUrl,:message,:providerOrderCode)
            ON CONFLICT (registration_id) DO UPDATE SET status=excluded.status,payment_url=excluded.payment_url,
            message=excluded.message,provider_order_code=excluded.provider_order_code,updated_at=now()
            """, nativeQuery = true)
    int upsert(@Param("id") UUID id, @Param("registrationId") UUID registrationId,
               @Param("userId") UUID userId, @Param("eventId") UUID eventId,
               @Param("amount") BigDecimal amount, @Param("provider") String provider,
               @Param("status") String status, @Param("paymentUrl") String paymentUrl,
               @Param("message") String message, @Param("providerOrderCode") String providerOrderCode);

    /**
     * The one mapping a webhook needs. Scoped by provider as well as order code: two gateways are free to
     * mint the same number, and paying the right amount against the wrong gateway is still a wrong trade.
     */
    @Query(value = "SELECT * FROM payment_authorizations "
            + "WHERE provider=:provider AND provider_order_code=:providerOrderCode", nativeQuery = true)
    Optional<PaymentAuthorization> findByProviderOrderCode(@Param("provider") String provider,
                                                           @Param("providerOrderCode") String providerOrderCode);

    /** One row per registration (the upsert conflicts on it), which is how the sandbox page finds its payment. */
    Optional<PaymentAuthorization> findByRegistrationId(UUID registrationId);

    @Modifying
    @Transactional
    @Query(value = "UPDATE payment_authorizations SET status=:status,updated_at=now() "
            + "WHERE registration_id=:registrationId", nativeQuery = true)
    int markStatus(@Param("registrationId") UUID registrationId, @Param("status") String status);
}
