package com.prestigeplanner.user.repository;

import com.prestigeplanner.user.entity.UserInboxEvent;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface UserInboxRepository extends JpaRepository<UserInboxEvent, UUID> {
    @Modifying
    @Query(
            value =
                    "insert into user_inbox(event_id,event_type) values (:eventId,:type) on"
                        + " conflict(event_id) do nothing",
            nativeQuery = true)
    int insertIfAbsent(@Param("eventId") UUID eventId, @Param("type") String type);

    default boolean begin(UUID eventId, String type) {
        return insertIfAbsent(eventId, type) > 0;
    }
}
