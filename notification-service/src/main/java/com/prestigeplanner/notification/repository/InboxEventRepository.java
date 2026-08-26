package com.prestigeplanner.notification.repository;

import com.prestigeplanner.notification.entity.InboxEvent;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.UUID;

public interface InboxEventRepository extends JpaRepository<InboxEvent, UUID> {
    @Modifying
    @Query("update InboxEvent e set e.deliveryCount = e.deliveryCount + 1 where e.eventId = :eventId")
    int incrementDelivery(@Param("eventId") UUID eventId);
}
