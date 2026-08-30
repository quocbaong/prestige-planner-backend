package com.prestigeplanner.event.repository;

import com.prestigeplanner.event.entity.EventInboxEvent;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Repository
public interface EventInboxRepository extends JpaRepository<EventInboxEvent, UUID> {
    @Modifying
    @Transactional
    @Query(value = """
            insert into event_inbox(event_id,event_type,correlation_id,delivery_count,received_at)
            values(:eventId,:eventType,:correlationId,1,now())
            on conflict(event_id) do nothing
            """, nativeQuery = true)
    int insertIfAbsent(
            @Param("eventId") UUID eventId,
            @Param("eventType") String eventType,
            @Param("correlationId") String correlationId);

    @Modifying
    @Transactional
    @Query("update EventInboxEvent e set e.deliveryCount = e.deliveryCount + 1 where e.eventId = :eventId")
    int incrementDelivery(@Param("eventId") UUID eventId);

    default boolean begin(UUID eventId, String eventType, String correlationId) {
        if (insertIfAbsent(eventId, eventType, correlationId) > 0) return true;
        incrementDelivery(eventId);
        return false;
    }
}
