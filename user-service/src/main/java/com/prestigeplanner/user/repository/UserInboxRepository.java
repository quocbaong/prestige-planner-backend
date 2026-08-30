package com.prestigeplanner.user.repository;

import com.prestigeplanner.user.entity.UserInboxEvent;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Repository
public interface UserInboxRepository extends JpaRepository<UserInboxEvent, UUID> {
    @Modifying
    @Transactional
    @Query(
            value =
                    "insert into user_inbox(event_id,event_type,correlation_id) values (:eventId,:type,:correlationId) on"
                        + " conflict(event_id) do nothing",
            nativeQuery = true)
    int insertIfAbsent(
            @Param("eventId") UUID eventId,
            @Param("type") String type,
            @Param("correlationId") String correlationId);

    @Modifying
    @Transactional
    @Query("update UserInboxEvent e set e.deliveryCount = e.deliveryCount + 1 where e.eventId = :eventId")
    int incrementDelivery(@Param("eventId") UUID eventId);

    default boolean begin(UUID eventId, String type) {
        return begin(eventId, type, eventId.toString());
    }

    default boolean begin(UUID eventId, String type, String correlationId) {
        if (insertIfAbsent(eventId, type, correlationId) > 0) return true;
        incrementDelivery(eventId);
        return false;
    }
}
