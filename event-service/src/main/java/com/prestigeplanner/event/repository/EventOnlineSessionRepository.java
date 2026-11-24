package com.prestigeplanner.event.repository;

import com.prestigeplanner.event.entity.EventOnlineSession;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface EventOnlineSessionRepository extends JpaRepository<EventOnlineSession, UUID> {
    Optional<EventOnlineSession> findByEventIdAndUserEmailIgnoreCase(UUID eventId, String userEmail);
    void deleteByEventIdAndUserEmailIgnoreCase(UUID eventId, String userEmail);
}
