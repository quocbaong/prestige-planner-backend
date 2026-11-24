package com.prestigeplanner.event.repository;

import com.prestigeplanner.event.entity.EventOnlineConfig;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface EventOnlineConfigRepository extends JpaRepository<EventOnlineConfig, UUID> {
    Optional<EventOnlineConfig> findByEventId(UUID eventId);
    void deleteByEventId(UUID eventId);
}
