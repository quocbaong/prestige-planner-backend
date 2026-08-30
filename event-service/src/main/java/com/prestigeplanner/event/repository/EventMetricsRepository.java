package com.prestigeplanner.event.repository;

import com.prestigeplanner.event.entity.EventOwnedMetrics;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Repository
public interface EventMetricsRepository extends JpaRepository<EventOwnedMetrics, UUID> {
    @Modifying
    @Transactional
    @Query(value = "insert into event_owned_metrics(event_id) values(:eventId) on conflict(event_id) do nothing", nativeQuery = true)
    int ensure(@Param("eventId") UUID eventId);

    @Modifying
    @Transactional
    @Query(value = "update event_owned_metrics set page_views = page_views + 1, updated_at = now() where event_id = :eventId", nativeQuery = true)
    int incrementPageViews(@Param("eventId") UUID eventId);

    @Modifying
    @Transactional
    @Query(value = "update event_owned_metrics set ticket_clicks = ticket_clicks + 1, updated_at = now() where event_id = :eventId", nativeQuery = true)
    int incrementTicketClicks(@Param("eventId") UUID eventId);

    @Modifying
    @Transactional
    @Query(value = "update event_owned_metrics set checkout_count = checkout_count + 1, updated_at = now() where event_id = :eventId", nativeQuery = true)
    int incrementCheckoutCount(@Param("eventId") UUID eventId);

    @Modifying
    @Transactional
    @Query(value = "update event_owned_metrics set completed_count = completed_count + 1, updated_at = now() where event_id = :eventId", nativeQuery = true)
    int incrementCompletedCount(@Param("eventId") UUID eventId);

    @Modifying
    @Transactional
    @Query(value = "update event_owned_metrics set checked_in_count = checked_in_count + 1, updated_at = now() where event_id = :eventId", nativeQuery = true)
    int incrementCheckedInCount(@Param("eventId") UUID eventId);
}
