package com.prestigeplanner.payment.repository;

import com.prestigeplanner.payment.entity.PaymentOutboxEvent;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public interface PaymentOutboxRepository extends JpaRepository<PaymentOutboxEvent, UUID> {
    @Modifying
    @Transactional
    @Query(value = "INSERT INTO payment_outbox(event_id,event_type,aggregate_id,payload) "
            + "VALUES (:eventId,:eventType,:aggregateId,cast(:payload as jsonb)) ON CONFLICT (event_id) DO NOTHING", nativeQuery = true)
    int append(@Param("eventId") UUID eventId, @Param("eventType") String eventType,
               @Param("aggregateId") UUID aggregateId, @Param("payload") String payload);

    @Query(value = """
            SELECT * FROM payment_outbox
            WHERE published_at IS NULL
              AND attempts < :maxAttempts
              AND (next_attempt_at IS NULL OR next_attempt_at <= now())
              AND (claimed_at IS NULL OR claimed_at < now() - interval '5 minutes')
            ORDER BY occurred_at, event_id
            LIMIT :batchSize
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<PaymentOutboxEvent> lockPendingBatch(@Param("maxAttempts") int maxAttempts,
                                              @Param("batchSize") int batchSize);

    @Modifying
    @Transactional
    @Query(value = "UPDATE payment_outbox SET claimed_at=now(),claimed_by=:claimId "
            + "WHERE event_id IN (:eventIds) AND published_at IS NULL", nativeQuery = true)
    int markClaimed(@Param("eventIds") List<UUID> eventIds, @Param("claimId") String claimId);

    @Modifying
    @Transactional
    @Query(value = "UPDATE payment_outbox SET published_at=now(),attempts=attempts+1,last_error=NULL, "
            + "claimed_at=NULL,claimed_by=NULL,next_attempt_at=NULL "
            + "WHERE event_id=:eventId AND published_at IS NULL AND claimed_by=:claimId", nativeQuery = true)
    int markPublished(@Param("eventId") UUID eventId, @Param("claimId") String claimId);

    @Modifying
    @Transactional
    @Query(value = "UPDATE payment_outbox SET attempts=attempts+1,last_error=:error,next_attempt_at=:nextAttemptAt, "
            + "claimed_at=NULL,claimed_by=NULL WHERE event_id=:eventId AND published_at IS NULL AND claimed_by=:claimId", nativeQuery = true)
    int markFailed(@Param("eventId") UUID eventId, @Param("claimId") String claimId,
                   @Param("error") String error, @Param("nextAttemptAt") Instant nextAttemptAt);
}
