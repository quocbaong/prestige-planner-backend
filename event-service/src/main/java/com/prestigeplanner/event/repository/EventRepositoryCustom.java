package com.prestigeplanner.event.repository;

import com.prestigeplanner.event.client.TicketCatalogSnapshot;
import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.dto.response.*;

import org.springframework.transaction.annotation.Transactional;

import java.util.*;

public interface EventRepositoryCustom {
    List<Map<String, Object>> events(String owner, String path, EventFilterRequest f);

    Optional<Map<String, Object>> byId(UUID id);

    Optional<Map<String, Object>> publicById(UUID id);

    Optional<Map<String, Object>> byOwner(UUID id, UUID owner);

    Optional<Map<String, Object>> bySlug(String slug);

    UUID insertEvent(UUID owner, CreateEventRequest r, String slug);

    void updateEvent(UUID id, UpdateEventRequest r, String slug);

    void deleteEvent(UUID id);

    void state(UUID id, String status, Boolean approved, Boolean pending, Boolean sales);

    boolean slugExists(String slug);

    List<Map<String, Object>> projections(UUID eid);

    void upsertTicketProjection(UUID eid, TicketCatalogSnapshot t);

    /**
     * Replaces the event's entire ticket projection with {@code snapshots}. An empty list
     * means "this event has no ticket types" and deletes every stored row - so a caller that
     * cannot tell an empty catalogue apart from a degraded read (the event GET path, say)
     * has to filter the empty case out before calling this.
     */
    @Transactional
    void replaceTicketProjections(UUID eid, List<TicketCatalogSnapshot> snapshots);

    int acceptedInvitationCount(UUID eid);

    List<Map<String, Object>> schedules(UUID eid);

    List<Map<String, Object>> timelines(UUID eid);

    Optional<Map<String, Object>> child(String table, UUID id, UUID eid);

    UUID insertSchedule(UUID eid, ScheduleRequest r);

    void updateSchedule(UUID id, UUID eid, ScheduleRequest r);

    UUID insertTimeline(UUID eid, TimelineRequest r);

    void updateTimeline(UUID id, UUID eid, TimelineRequest r);

    void deleteChild(String table, UUID id, UUID eid);

    List<Map<String, Object>> venues(UUID owner);

    Optional<Map<String, Object>> venue(UUID id, UUID owner);

    UUID insertVenue(UUID owner, VenueRequest r);

    void updateVenue(UUID id, UUID owner, VenueRequest r);

    void deleteVenue(UUID id, UUID owner);

    List<Map<String, Object>> invitations(UUID eid);

    List<UUID> insertInvites(UUID eid, UUID owner, InvitationRequest r);

    Optional<Map<String, Object>> invite(String token);

    void acceptInvite(UUID id);

    void outbox(
            UUID id,
            UUID aggregateId,
            String type,
            Map<String, Object> payload,
            String correlationId,
            String topic);

    List<Map<String, Object>> claimOutbox(String worker, int limit);

    void markOutboxPublished(UUID id, String worker);

    void markOutboxFailed(UUID id, String worker, String error, int maxAttempts);

    boolean beginInbox(UUID messageId, String type, String correlationId);

    void incrementMetric(UUID eventId, String column);

    List<Map<String, Object>> templates(UUID owner);

    UUID insertTemplate(UUID owner, TemplateRequest r, String json1, String json2, String json3);

    Optional<Map<String, Object>> review(UUID eid, UUID uid);

    List<Map<String, Object>> reviews(UUID uid);

    List<Map<String, Object>> eventReviews(UUID eid);

    UUID upsertReview(UUID uid, ReviewRequest r);

    List<Map<String, Object>> adminEvents(String status);

    void adminState(UUID id, String state);

    EventMetricResponse metric(UUID id);

    void saveSetting(String k, String v, String type, UUID by);

    List<Map<String, Object>> settings();
}
