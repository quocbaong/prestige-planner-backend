package com.prestigeplanner.event.repository;

import com.prestigeplanner.event.entity.EventOutboxEvent;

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
public interface EventOutboxRepository extends JpaRepository<EventOutboxEvent, UUID> {
    @Modifying
    @Transactional
    @Query(value = """
            insert into event_outbox(
                event_id,topic,event_key,event_type,aggregate_id,correlation_id,payload,occurred_at)
            values(:eventId,:topic,:eventKey,:eventType,:aggregateId,:correlationId,cast(:payload as jsonb),now())
            on conflict(event_id) do nothing
            """, nativeQuery = true)
    int append(
            @Param("eventId") UUID eventId,
            @Param("topic") String topic,
            @Param("eventKey") String eventKey,
            @Param("eventType") String eventType,
            @Param("aggregateId") UUID aggregateId,
            @Param("correlationId") String correlationId,
            @Param("payload") String payload);

    @Transactional
    @Query(value = """
            with candidates as (
                select event_id
                  from event_outbox
                 where published_at is null
                   and dead_lettered_at is null
                   and attempts < :maxAttempts
                   and next_attempt_at <= now()
                   and (locked_at is null or locked_at < :staleBefore)
                 order by occurred_at, event_id
                 for update skip locked
                 limit :batchSize
            )
            update event_outbox o
               set locked_at = now(), locked_by = :worker
              from candidates c
             where o.event_id = c.event_id
            returning o.*
            """, nativeQuery = true)
    List<EventOutboxEvent> claimBatch(
            @Param("worker") String worker,
            @Param("maxAttempts") int maxAttempts,
            @Param("staleBefore") Instant staleBefore,
            @Param("batchSize") int batchSize);

    @Modifying
    @Transactional
    @Query(value = """
            update event_outbox
               set published_at = now(), attempts = attempts + 1,
                   last_error = null, locked_at = null, locked_by = null
             where event_id = :eventId and locked_by = :worker
            """, nativeQuery = true)
    int markPublished(@Param("eventId") UUID eventId, @Param("worker") String worker);

    @Modifying
    @Transactional
    @Query(value = """
            update event_outbox
               set attempts = attempts + 1,
                   last_error = :error,
                   next_attempt_at = now() + (least(attempts + 1, 10) * interval '10 seconds'),
                   dead_lettered_at = case when attempts + 1 >= :maxAttempts then now() else dead_lettered_at end,
                   dead_letter_reason = case when attempts + 1 >= :maxAttempts then :error else dead_letter_reason end,
                   locked_at = null,
                   locked_by = null
             where event_id = :eventId and locked_by = :worker
            """, nativeQuery = true)
    int markFailed(
            @Param("eventId") UUID eventId,
            @Param("worker") String worker,
            @Param("error") String error,
            @Param("maxAttempts") int maxAttempts);
}
