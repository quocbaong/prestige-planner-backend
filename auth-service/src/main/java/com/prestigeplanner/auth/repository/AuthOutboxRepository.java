package com.prestigeplanner.auth.repository;

import com.prestigeplanner.auth.entity.AuthOutboxEvent;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface AuthOutboxRepository extends JpaRepository<AuthOutboxEvent, UUID> {
    @Modifying
    @Transactional
    @Query(
            value =
                    "insert into auth_outbox(event_id,event_type,aggregate_id,payload) values"
                            + " (:eventId,:type,:aggregateId,cast(:payload as jsonb))",
            nativeQuery = true)
    void append(
            @Param("eventId") UUID eventId,
            @Param("type") String type,
            @Param("aggregateId") UUID aggregateId,
            @Param("payload") String payload);

    @Transactional
    @Query(value = """
            WITH candidates AS (
                SELECT event_id
                FROM auth_outbox
                WHERE published_at IS NULL
                  AND attempts < :maxAttempts
                  AND (claimed_at IS NULL OR claimed_at < :staleBefore)
                ORDER BY occurred_at, event_id
                FOR UPDATE SKIP LOCKED
                LIMIT :batchSize
            )
            UPDATE auth_outbox AS outbox
               SET claimed_at = now(), claimed_by = :publisherId
              FROM candidates
             WHERE outbox.event_id = candidates.event_id
            RETURNING outbox.*
            """, nativeQuery = true)
    List<AuthOutboxEvent> claimBatch(
            @Param("publisherId") String publisherId,
            @Param("maxAttempts") int maxAttempts,
            @Param("staleBefore") Instant staleBefore,
            @Param("batchSize") int batchSize);

    @Modifying
    @Transactional
    @Query("""
            update AuthOutboxEvent e
               set e.publishedAt = CURRENT_TIMESTAMP,
                   e.attempts = e.attempts + 1,
                   e.lastError = null,
                   e.claimedAt = null,
                   e.claimedBy = null
             where e.eventId = :eventId
               and e.claimedBy = :publisherId
            """)
    int markPublished(
            @Param("eventId") UUID eventId,
            @Param("publisherId") String publisherId);

    @Modifying
    @Transactional
    @Query("""
            update AuthOutboxEvent e
               set e.attempts = e.attempts + 1,
                   e.lastError = :lastError,
                   e.claimedAt = null,
                   e.claimedBy = null
             where e.eventId = :eventId
               and e.claimedBy = :publisherId
            """)
    int recordFailure(
            @Param("eventId") UUID eventId,
            @Param("publisherId") String publisherId,
            @Param("lastError") String lastError);

    /**
     * Drops published rows older than the cutoff. Nothing ever reads them back, so a delivered
     * payload sitting in the table is pure liability -- and for auth.otp.requested it used to be a
     * live code. Unpublished rows are deliberately untouched: they are still owed a publish.
     */
    @Modifying
    @Transactional
    @Query(
            value =
                    "delete from auth_outbox"
                            + " where published_at is not null and published_at < :cutoff",
            nativeQuery = true)
    int deletePublishedBefore(@Param("cutoff") Instant cutoff);
}
