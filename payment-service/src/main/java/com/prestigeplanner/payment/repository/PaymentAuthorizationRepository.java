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
import java.time.Instant;
import java.util.List;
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
            ON CONFLICT (registration_id) DO UPDATE SET provider=excluded.provider,status=excluded.status,
            payment_url=excluded.payment_url,message=excluded.message,
            provider_order_code=excluded.provider_order_code,updated_at=now()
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

    /**
     * The same row, held for the rest of the caller's transaction.
     *
     * <p>A retry that finds a dead link has to replace it under a new order code. Two concurrent retries
     * must agree on one replacement; without this lock both would read the same dead code, derive the same
     * replacement code and race the gateway, turning a retry into a duplicate-order 500.
     */
    @Query(value = "SELECT * FROM payment_authorizations WHERE registration_id=:registrationId FOR UPDATE",
            nativeQuery = true)
    Optional<PaymentAuthorization> findByRegistrationIdForUpdate(@Param("registrationId") UUID registrationId);

    @Modifying
    @Transactional
    @Query(value = "UPDATE payment_authorizations SET status=:status,updated_at=now() "
            + "WHERE registration_id=:registrationId", nativeQuery = true)
    int markStatus(@Param("registrationId") UUID registrationId, @Param("status") String status);

    /**
     * Writes a terminal conclusion only while the row is still waiting.
     *
     * <p>A mismatch is a reason to stop asking, not a verdict that may overwrite one already reached: a
     * late, bogus delivery for a booking that has since settled must not turn SUCCEEDED back into
     * AMOUNT_MISMATCH. The {@code status='PENDING'} predicate is what makes that impossible.
     */
    @Modifying
    @Transactional
    @Query(value = "UPDATE payment_authorizations SET status=:status,updated_at=now() "
            + "WHERE registration_id=:registrationId AND status='PENDING'", nativeQuery = true)
    int markStatusIfPending(@Param("registrationId") UUID registrationId, @Param("status") String status);

    /**
     * Authorisations the webhook never settled, oldest first, so the reconciliation job can ask the gateway
     * itself what happened to them. Only rows that have a gateway reference can be asked about at all.
     *
     * <p>Bounded by {@code limit} on purpose: every row costs one outbound HTTP call, and a backlog must be
     * worked down over several passes rather than in one burst that starves the request threads.
     */
    @Query(value = "SELECT * FROM payment_authorizations WHERE status='PENDING' "
            + "AND provider_order_code IS NOT NULL AND updated_at < :cutoff "
            + "ORDER BY updated_at LIMIT :limit", nativeQuery = true)
    List<PaymentAuthorization> findUnsettledPending(@Param("cutoff") Instant cutoff, @Param("limit") int limit);
}
