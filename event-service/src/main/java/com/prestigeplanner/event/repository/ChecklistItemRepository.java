package com.prestigeplanner.event.repository;

import com.prestigeplanner.event.entity.EventChecklistItem;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ChecklistItemRepository extends JpaRepository<EventChecklistItem, UUID> {
    List<EventChecklistItem> findByEventIdOrderBySortOrderAscCreatedAtAsc(UUID eventId);

    Optional<EventChecklistItem> findByIdAndEventId(UUID id, UUID eventId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<EventChecklistItem> findForUpdateByIdAndEventId(UUID id, UUID eventId);
}
