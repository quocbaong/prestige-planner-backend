package com.prestigeplanner.notification.repository;

import com.prestigeplanner.notification.entity.InboxEvent;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;

public interface InboxEventRepository extends JpaRepository<InboxEvent, UUID> {
    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO notification_inbox(event_id, event_type, correlation_id, delivery_count, received_at)
            VALUES (:eventId, :eventType, :correlationId, 1, now())
            ON CONFLICT (event_id) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("eventId") UUID eventId,
                       @Param("eventType") String eventType,
                       @Param("correlationId") String correlationId);

    @Transactional
    @Modifying
    @Query("update InboxEvent e set e.deliveryCount = e.deliveryCount + 1 where e.eventId = :eventId")
    int incrementDelivery(@Param("eventId") UUID eventId);
}
