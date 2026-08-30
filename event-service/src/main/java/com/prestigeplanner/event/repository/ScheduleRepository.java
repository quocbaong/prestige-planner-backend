package com.prestigeplanner.event.repository;

import com.prestigeplanner.event.entity.EventSchedule;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ScheduleRepository extends JpaRepository<EventSchedule, UUID> {
    List<EventSchedule> findByEventIdOrderBySortOrderAscStartTimeAsc(UUID eventId);
    Optional<EventSchedule> findByIdAndEventId(UUID id, UUID eventId);
}
