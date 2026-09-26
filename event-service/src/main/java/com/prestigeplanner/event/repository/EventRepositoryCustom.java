package com.prestigeplanner.event.repository;

import com.prestigeplanner.event.client.TicketCatalogSnapshot;
import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.entity.*;

import org.springframework.transaction.annotation.Transactional;

import java.util.*;

public interface EventRepositoryCustom {
    List<Event> events(String owner, String path, EventFilterRequest f);

    Optional<Event> byId(UUID id);

    Optional<Event> publicById(UUID id);

    Optional<Event> byOwner(UUID id, UUID owner);

    Optional<Event> bySlug(String slug);

    UUID insertEvent(UUID owner, CreateEventRequest r, String slug);

    void updateEvent(UUID id, UpdateEventRequest r, String slug);

    void deleteEvent(UUID id);

    void state(UUID id, String status, Boolean approved, Boolean pending, Boolean sales);

    boolean slugExists(String slug);

    List<EventTicketTypeProjection> projections(UUID eid);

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

    List<EventSchedule> schedules(UUID eid);

    List<EventTimeline> timelines(UUID eid);

    void outbox(
            UUID id,
            UUID aggregateId,
            String type,
            Map<String, Object> payload,
            String correlationId,
            String topic);

    /**
     * The outbox delivery slice, and the one place a {@code Map} still crosses this boundary: these
     * rows are read by the publisher loop rather than by a domain service, and are handed on as
     * message bodies rather than mapped onto a DTO. Left as-is on purpose.
     */
    List<Map<String, Object>> claimOutbox(String worker, int limit);

    void markOutboxPublished(UUID id, String worker);

    void markOutboxFailed(UUID id, String worker, String error, int maxAttempts);

    boolean beginInbox(UUID messageId, String type, String correlationId);

    List<Event> adminEvents(String status);
}
