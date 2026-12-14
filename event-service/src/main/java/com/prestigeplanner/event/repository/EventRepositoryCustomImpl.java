package com.prestigeplanner.event.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.event.client.TicketCatalogSnapshot;
import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.entity.*;
import com.prestigeplanner.event.kafka.event.KafkaEventEnvelope;
import com.prestigeplanner.event.support.EventExceptions;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

@Component
public class EventRepositoryCustomImpl implements EventRepositoryCustom {
    private final EventRepository events;
    private final TicketProjectionRepository ticketProjections;
    private final ScheduleRepository schedules;
    private final TimelineRepository timelines;
    private final InvitationRepository invitations;
    private final EventMetricsRepository metrics;
    private final EventInboxRepository inbox;
    private final EventOutboxRepository outbox;
    private final ObjectMapper json;

    public EventRepositoryCustomImpl(
            @Lazy EventRepository events,
            TicketProjectionRepository ticketProjections,
            ScheduleRepository schedules,
            TimelineRepository timelines,
            InvitationRepository invitations,
            EventMetricsRepository metrics,
            EventInboxRepository inbox,
            EventOutboxRepository outbox,
            ObjectMapper json) {
        this.events = events;
        this.ticketProjections = ticketProjections;
        this.schedules = schedules;
        this.timelines = timelines;
        this.invitations = invitations;
        this.metrics = metrics;
        this.inbox = inbox;
        this.outbox = outbox;
        this.json = json;
    }

    @Override
    public List<Event> events(String owner, String path, EventFilterRequest filter) {
        UUID ownerId = owner == null ? null : UUID.fromString(owner);
        return events.searchEvents(
                ownerId,
                search(filter),
                filter == null ? null : filter.getCategory(),
                filter == null ? null : filter.getStatus(),
                filter == null ? null : trimmedOrNull(filter.getCity()),
                filter == null ? null : filter.getStartDateFrom(),
                filter == null ? null : filter.getStartDateTo(),
                filter == null ? null : filter.getEndDateFrom(),
                filter == null ? null : filter.getIsFeatured());
    }

    private static String search(EventFilterRequest filter) {
        return filter == null || filter.getSearch() == null || filter.getSearch().isBlank()
                ? null : filter.getSearch();
    }

    private static String trimmedOrNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    @Override
    public Optional<Event> byId(UUID id) {
        return events.findById(id);
    }

    @Override
    public Optional<Event> publicById(UUID id) {
        return events.findById(id).filter(e -> EventStatus.PUBLISHED.equals(e.getStatus()));
    }

    @Override
    public Optional<Event> byOwner(UUID id, UUID owner) {
        return events.findByIdAndOrganizerId(id, owner);
    }

    @Override
    @Transactional
    public UUID insertEvent(UUID owner, CreateEventRequest request, String slug) {
        UUID id = UUID.randomUUID();
        boolean isOnline = EventExceptions.isOnlinePayload(request);
        String eventFormat = isOnline ? "ONLINE" : "OFFLINE";
        String venue = blankToNull(request.getVenue());
        String address = blankToNull(request.getAddress());
        String city = blankToNull(request.getCity());
        events.insertEvent(
                id, owner, request.getTitle(), slug, request.getDescription(), request.getShortDesc(),
                category(request.getCategory()), venue, address, city, eventFormat,
                request.getLatitude(), request.getLongitude(), timezone(request.getTimezone()),
                request.getStartDate(), request.getEndDate(), request.getRegistrationDeadline(),
                request.getMaxAttendees(), pgArray(request.getTags()), request.getBannerUrl(), request.getThumbnailUrl());
        metrics.ensure(id);
        return id;
    }

    @Override
    @Transactional
    public int updateEvent(UUID id, UpdateEventRequest request, String slug) {
        String eventFormat = request.getEventFormat() != null && !request.getEventFormat().isBlank()
                ? request.getEventFormat().trim().toUpperCase(Locale.ROOT)
                : null;
        return events.updateEvent(
                id, request.getTitle(), slug, request.getDescription(), request.getShortDesc(),
                nullableCategory(request.getCategory()), request.getVenue(), request.getAddress(), request.getCity(),
                eventFormat,
                request.getLatitude(), request.getLongitude(), request.getTimezone(), request.getStartDate(),
                request.getEndDate(), request.getRegistrationDeadline(), request.getMaxAttendees(),
                nullablePgArray(request.getTags()), request.getBannerUrl(), request.getThumbnailUrl(),
                request.getExpectedVersion());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    @Override
    public void deleteEvent(UUID id) {
        events.deleteEvent(id);
    }

    @Override
    public void state(UUID id, String status, Boolean approved, Boolean pending, Boolean sales) {
        events.updateState(id, status, approved, pending, sales);
    }

    @Override
    public List<EventTicketTypeProjection> projections(UUID eventId) {
        return ticketProjections.findByEventIdOrderByUpdatedAtAsc(eventId);
    }

    @Override
    public void upsertTicketProjection(UUID eventId, TicketCatalogSnapshot snapshot) {
        ticketProjections.upsert(
                snapshot.getId(), eventId, snapshot.getName(), snapshot.getDescription(),
                defaultValue(snapshot.getPrice(), BigDecimal.ZERO), defaultValue(snapshot.getTotalQuantity(), 0),
                defaultValue(snapshot.getSoldQuantity(), 0), defaultValue(snapshot.getMaxPerOrder(), 10),
                snapshot.getSaleStartDate(), snapshot.getSaleEndDate(),
                defaultValue(snapshot.getActive(), true), eventId, snapshot.getUpdatedAt());
    }

    @Override
    @Transactional
    public void replaceTicketProjections(UUID eventId, List<TicketCatalogSnapshot> snapshots) {
        if (snapshots == null) return;
        if (snapshots.isEmpty()) {
            ticketProjections.deleteByEventId(eventId);
            return;
        }
        List<UUID> ids = snapshots.stream().map(TicketCatalogSnapshot::getId).toList();
        ticketProjections.deleteByEventIdAndIdNotIn(eventId, ids);
        snapshots.forEach(snapshot -> upsertTicketProjection(eventId, snapshot));
    }

    @Override
    public int acceptedInvitationCount(UUID eventId) {
        return invitations.countAcceptedByEventId(eventId);
    }

    @Override
    public List<EventSchedule> schedules(UUID eventId) {
        return schedules.findByEventIdOrderBySortOrderAscStartTimeAsc(eventId);
    }

    @Override
    public List<EventTimeline> timelines(UUID eventId) {
        return timelines.findByEventIdOrderBySortOrderAscDueDateAsc(eventId);
    }

    @Override
    public void outbox(UUID id, UUID aggregateId, String type, Map<String, Object> payload,
                       String correlationId, String topic) {
        try {
            var envelope = new KafkaEventEnvelope<>(
                    id,
                    type,
                    1,
                    "v1",
                    aggregateId,
                    "Event",
                    Instant.now().toString(),
                    "event-service",
                    correlationId,
                    correlationId,
                    payload.get("organizerId"),
                    null,
                    payload);
            outbox.append(id, topic, aggregateId.toString(), type, aggregateId, correlationId,
                    json.writeValueAsString(envelope));
        } catch (Exception error) {
            throw new IllegalStateException("Cannot serialize event outbox", error);
        }
    }

    @Override
    public List<Map<String, Object>> claimOutbox(String worker, int limit) {
        return outbox.claimBatch(worker, 10, Instant.now().minus(Duration.ofMinutes(5)), limit)
                .stream().map(this::outboxMap).toList();
    }

    @Override
    public void markOutboxPublished(UUID id, String worker) {
        outbox.markPublished(id, worker);
    }

    @Override
    public void markOutboxFailed(UUID id, String worker, String error, int maxAttempts) {
        String message = error == null ? "unknown" : error.substring(0, Math.min(2000, error.length()));
        outbox.markFailed(id, worker, message, maxAttempts);
    }

    @Override
    public boolean beginInbox(UUID messageId, String type, String correlationId) {
        return inbox.begin(messageId, type, correlationId);
    }

    @Override
    public List<Event> adminEvents(String status) {
        return events.searchEvents(null, null, null, status, null, null, null, null, null).stream()
                .filter(event -> event.getStatus() != EventStatus.DRAFT || event.isPendingApproval())
                .toList();
    }

    private Map<String, Object> outboxMap(EventOutboxEvent event) {
        Map<String, Object> map = new LinkedHashMap<>();
        put(map, "event_id", event.getEventId()); put(map, "topic", event.getTopic()); put(map, "event_key", event.getEventKey());
        put(map, "event_type", event.getEventType()); put(map, "aggregate_id", event.getAggregateId());
        put(map, "correlation_id", event.getCorrelationId()); put(map, "payload", event.getPayload());
        put(map, "occurred_at", event.getOccurredAt()); put(map, "published_at", event.getPublishedAt()); put(map, "attempts", event.getAttempts());
        put(map, "last_error", event.getLastError()); put(map, "locked_at", event.getLockedAt()); put(map, "locked_by", event.getLockedBy());
        put(map, "next_attempt_at", event.getNextAttemptAt()); put(map, "dead_lettered_at", event.getDeadLetteredAt());
        put(map, "dead_letter_reason", event.getDeadLetterReason());
        return map;
    }

    private static void put(Map<String, Object> map, String key, Object value) { map.put(key, value); }
    private static String category(String value) { return value == null || value.isBlank() ? "OTHER" : value.toUpperCase(Locale.ROOT); }
    private static String nullableCategory(String value) { return value == null || value.isBlank() ? null : value.toUpperCase(Locale.ROOT); }
    private static String timezone(String value) { return value == null || value.isBlank() ? "UTC" : value; }
    private static <T> T defaultValue(T value, T fallback) { return value == null ? fallback : value; }
    private static String pgArray(List<String> values) {
        if (values == null || values.isEmpty()) return "{}";
        return "{" + values.stream().map(value -> "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"").collect(java.util.stream.Collectors.joining(",")) + "}";
    }
    private static String nullablePgArray(List<String> values) { return values == null ? null : pgArray(values); }
}
