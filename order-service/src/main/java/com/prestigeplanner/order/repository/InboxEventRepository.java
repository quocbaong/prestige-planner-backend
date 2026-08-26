package com.prestigeplanner.order.repository;

import com.prestigeplanner.order.entity.InboxEvent;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Repository
public interface InboxEventRepository extends JpaRepository<InboxEvent, UUID> {
    @Modifying
    @Transactional
    @Query(value = """
            insert into inbox_event(event_id, event_type, correlation_id, delivery_count, received_at)
            values (:eventId, :eventType, :correlationId, 1, now())
            on conflict (event_id) do nothing
            """, nativeQuery = true)
    int insertIfAbsent(
            @Param("eventId") UUID eventId,
            @Param("eventType") String eventType,
            @Param("correlationId") String correlationId);

    @Modifying
    @Transactional
    @Query(value = "update inbox_event set delivery_count = delivery_count + 1 where event_id = :eventId", nativeQuery = true)
    int incrementDeliveryCount(@Param("eventId") UUID eventId);
}
