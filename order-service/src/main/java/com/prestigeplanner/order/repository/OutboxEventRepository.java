package com.prestigeplanner.order.repository;

import com.prestigeplanner.order.entity.OutboxEvent;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Repository
public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {
    @Query(value = """
            select *
              from outbox_event
             where published_at is null
               and attempts < :maxAttempts
               and (next_attempt_at is null or next_attempt_at <= now())
               and (claimed_at is null or claimed_at < now() - interval '5 minutes')
             order by occurred_at, event_id
             for update skip locked
             limit :batchSize
            """, nativeQuery = true)
    List<OutboxEvent> lockPendingBatch(
            @Param("maxAttempts") int maxAttempts,
            @Param("batchSize") int batchSize);

    @Modifying
    @Transactional
    @Query(value = """
            update outbox_event
               set claimed_at = now(), claimed_by = :claimId
             where event_id in (:eventIds)
            """, nativeQuery = true)
    int markClaimed(@Param("eventIds") List<UUID> eventIds, @Param("claimId") String claimId);

    @Modifying
    @Transactional
    @Query(value = """
            update outbox_event
               set published_at = now(), attempts = attempts + 1,
                   last_error = null, claimed_at = null, claimed_by = null,
                   next_attempt_at = null
             where event_id = :eventId
               and published_at is null
               and claimed_by = :claimId
            """, nativeQuery = true)
    int markPublished(@Param("eventId") UUID eventId, @Param("claimId") String claimId);

    @Modifying
    @Transactional
    @Query(value = """
            update outbox_event
               set attempts = attempts + 1, last_error = :error,
                   next_attempt_at = :nextAttemptAt,
                   claimed_at = null, claimed_by = null
             where event_id = :eventId
               and published_at is null
               and claimed_by = :claimId
            """, nativeQuery = true)
    int markFailed(
            @Param("eventId") UUID eventId,
            @Param("claimId") String claimId,
            @Param("error") String error,
            @Param("nextAttemptAt") OffsetDateTime nextAttemptAt);
}
