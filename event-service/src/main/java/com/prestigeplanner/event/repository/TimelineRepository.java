package com.prestigeplanner.event.repository;

import com.prestigeplanner.event.entity.EventTimeline;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface TimelineRepository extends JpaRepository<EventTimeline, UUID> {
    List<EventTimeline> findByEventIdOrderBySortOrderAscDueDateAsc(UUID eventId);
    Optional<EventTimeline> findByIdAndEventId(UUID id, UUID eventId);
}
