package com.prestigeplanner.payment.repository;

import com.prestigeplanner.payment.entity.WebhookEvent;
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
public interface PaymentWebhookRepository extends JpaRepository<WebhookEvent, UUID> {
    /**
     * @return 1 when this call inserted the row, 0 when the same delivery had already been recorded. The
     *         zero is the whole point: it is decided by the unique index, so two threads racing on the
     *         same payload cannot both be told they were first.
     */
    @Modifying
    @Transactional
    @Query(value = "INSERT INTO webhook_events(id,provider,provider_event_id,order_code,amount,status,outcome) "
            + "VALUES (:id,:provider,:providerEventId,:orderCode,:amount,:status,:outcome) "
            + "ON CONFLICT (provider, provider_event_id) DO NOTHING", nativeQuery = true)
    int insertIfNew(@Param("id") UUID id, @Param("provider") String provider,
                    @Param("providerEventId") String providerEventId, @Param("orderCode") String orderCode,
                    @Param("amount") BigDecimal amount, @Param("status") String status,
                    @Param("outcome") String outcome);

    @Modifying
    @Transactional
    @Query(value = "UPDATE webhook_events SET outcome=:outcome WHERE id=:id", nativeQuery = true)
    int recordOutcome(@Param("id") UUID id, @Param("outcome") String outcome);

    /**
     * Rewrites the conclusion of a delivery that is already recorded, found by the same natural key the
     * insert uses. Reconciliation needs this when it settles money a non-settling delivery (a mismatch or
     * a failed attempt) left a receipt for: the receipt must end up saying what actually happened, not
     * what the earlier attempt guessed.
     */
    @Modifying
    @Transactional
    @Query(value = "UPDATE webhook_events SET outcome=:outcome "
            + "WHERE provider=:provider AND provider_event_id=:providerEventId", nativeQuery = true)
    int recordOutcome(@Param("provider") String provider, @Param("providerEventId") String providerEventId,
                      @Param("outcome") String outcome);
}
