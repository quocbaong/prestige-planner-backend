package com.prestigeplanner.auth.repository;

import com.prestigeplanner.auth.entity.AuthOutboxEvent;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.UUID;

public interface AuthOutboxRepository extends JpaRepository<AuthOutboxEvent, UUID> {
    @Modifying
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
}
