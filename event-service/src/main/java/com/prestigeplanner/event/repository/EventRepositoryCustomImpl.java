package com.prestigeplanner.event.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.event.client.TicketCatalogSnapshot;
import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.entity.*;
import com.prestigeplanner.event.kafka.event.KafkaEventEnvelope;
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
    private final VenueRepository venues;
    private final InvitationRepository invitations;
    private final TemplateRepository templates;
    private final ReviewRepository reviews;
    private final EventMetricsRepository metrics;
    private final EventInboxRepository inbox;
    private final EventOutboxRepository outbox;
    private final EventSettingRepository settings;
    private final ObjectMapper json;

    public EventRepositoryCustomImpl(
            @Lazy EventRepository events,
            TicketProjectionRepository ticketProjections,
            ScheduleRepository schedules,
            TimelineRepository timelines,
            VenueRepository venues,
            InvitationRepository invitations,
            TemplateRepository templates,
            ReviewRepository reviews,
            EventMetricsRepository metrics,
            EventInboxRepository inbox,
            EventOutboxRepository outbox,
            EventSettingRepository settings,
            ObjectMapper json) {
        this.events = events;
        this.ticketProjections = ticketProjections;
        this.schedules = schedules;
        this.timelines = timelines;
        this.venues = venues;
        this.invitations = invitations;
        this.templates = templates;
        this.reviews = reviews;
        this.metrics = metrics;
        this.inbox = inbox;
        this.outbox = outbox;
        this.settings = settings;
        this.json = json;
    }

    @Override
    public List<Map<String, Object>> events(String owner, String path, EventFilterRequest filter) {
        UUID ownerId = owner == null ? null : UUID.fromString(owner);
        return events.searchEvents(
                        ownerId,
                        search(filter),
                        filter == null ? null : filter.getCategory(),
                        filter == null ? null : filter.getStatus(),
                        filter == null ? null : filter.getCity(),
                        filter == null ? null : filter.getStartDateFrom(),
                        filter == null ? null : filter.getStartDateTo(),
                        filter == null ? null : filter.getEndDateFrom(),
                        filter == null ? null : filter.getIsFeatured())
                .stream()
                .map(this::eventMap)
                .toList();
    }

    private static String search(EventFilterRequest filter) {
        return filter == null || filter.getSearch() == null || filter.getSearch().isBlank()
                ? null : filter.getSearch();
    }

    @Override
    public Optional<Map<String, Object>> byId(UUID id) {
        return events.findById(id).map(this::eventMap);
    }

    @Override
    public Optional<Map<String, Object>> publicById(UUID id) {
        return events.findById(id)
                .filter(e -> EventStatus.PUBLISHED.equals(e.getStatus()))
                .map(this::eventMap);
    }

    @Override
    public Optional<Map<String, Object>> byOwner(UUID id, UUID owner) {
        return events.findByIdAndOrganizerId(id, owner).map(this::eventMap);
    }

    @Override
    public Optional<Map<String, Object>> bySlug(String slug) {
        return events.findPublishedBySlug(slug).map(this::eventMap);
    }

    @Override
    @Transactional
    public UUID insertEvent(UUID owner, CreateEventRequest request, String slug) {
        UUID id = UUID.randomUUID();
        events.insertEvent(
                id, owner, request.getTitle(), slug, request.getDescription(), request.getShortDesc(),
                category(request.getCategory()), request.getVenue(), request.getAddress(), request.getCity(),
                request.getLatitude(), request.getLongitude(), timezone(request.getTimezone()),
                request.getStartDate(), request.getEndDate(), request.getRegistrationDeadline(),
                request.getMaxAttendees(), pgArray(request.getTags()), request.getBannerUrl(), request.getThumbnailUrl());
        metrics.ensure(id);
        return id;
    }

    @Override
    @Transactional
    public void updateEvent(UUID id, UpdateEventRequest request, String slug) {
        events.updateEvent(
                id, request.getTitle(), slug, request.getDescription(), request.getShortDesc(),
                nullableCategory(request.getCategory()), request.getVenue(), request.getAddress(), request.getCity(),
                request.getLatitude(), request.getLongitude(), request.getTimezone(), request.getStartDate(),
                request.getEndDate(), request.getRegistrationDeadline(), request.getMaxAttendees(),
                nullablePgArray(request.getTags()), request.getBannerUrl(), request.getThumbnailUrl());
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
    public boolean slugExists(String slug) {
        return events.slugExists(slug);
    }

    @Override
    public List<Map<String, Object>> projections(UUID eventId) {
        return ticketProjections.findByEventIdOrderByUpdatedAtAsc(eventId).stream()
                .map(this::ticketMap)
                .toList();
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
    public List<Map<String, Object>> schedules(UUID eventId) {
        return schedules.findByEventIdOrderBySortOrderAscStartTimeAsc(eventId).stream()
                .map(this::scheduleMap)
                .toList();
    }

    @Override
    public List<Map<String, Object>> timelines(UUID eventId) {
        return timelines.findByEventIdOrderBySortOrderAscDueDateAsc(eventId).stream()
                .map(this::timelineMap)
                .toList();
    }

    @Override
    public Optional<Map<String, Object>> child(String table, UUID id, UUID eventId) {
        return switch (table) {
            case "event_schedules" -> schedules.findByIdAndEventId(id, eventId).map(this::scheduleMap);
            case "event_timelines" -> timelines.findByIdAndEventId(id, eventId).map(this::timelineMap);
            case "invitations" -> invitations.findByIdAndEventId(id, eventId).map(i -> invitationMap(i, eventTitle(eventId)));
            default -> throw new IllegalArgumentException("Unsupported child table: " + table);
        };
    }

    @Override
    public UUID insertSchedule(UUID eventId, ScheduleRequest request) {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        schedules.save(EventSchedule.builder()
                .id(id).eventId(eventId).title(request.getTitle()).description(request.getDescription())
                .startTime(request.getStartTime()).endTime(request.getEndTime()).speaker(request.getSpeaker())
                .location(request.getLocation()).icon(request.getIcon()).sortOrder(value(request.getSortOrder()))
                .createdAt(now).updatedAt(now).build());
        return id;
    }

    @Override
    public void updateSchedule(UUID id, UUID eventId, ScheduleRequest request) {
        schedules.findByIdAndEventId(id, eventId).ifPresent(schedule -> {
            if (request.getTitle() != null) schedule.setTitle(request.getTitle());
            if (request.getDescription() != null) schedule.setDescription(request.getDescription());
            if (request.getStartTime() != null) schedule.setStartTime(request.getStartTime());
            if (request.getEndTime() != null) schedule.setEndTime(request.getEndTime());
            if (request.getSpeaker() != null) schedule.setSpeaker(request.getSpeaker());
            if (request.getLocation() != null) schedule.setLocation(request.getLocation());
            if (request.getIcon() != null) schedule.setIcon(request.getIcon());
            if (request.getSortOrder() != null) schedule.setSortOrder(request.getSortOrder());
            schedule.setUpdatedAt(Instant.now());
            schedules.save(schedule);
        });
    }

    @Override
    public UUID insertTimeline(UUID eventId, TimelineRequest request) {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        timelines.save(EventTimeline.builder()
                .id(id).eventId(eventId).title(request.getTitle()).description(request.getDescription())
                .dueDate(request.getDueDate()).status(defaultText(request.getStatus(), "PENDING"))
                .assignee(request.getAssignee()).priority(defaultText(request.getPriority(), "NORMAL"))
                .progress(value(request.getProgress())).sortOrder(value(request.getSortOrder()))
                .createdAt(now).updatedAt(now).build());
        return id;
    }

    @Override
    public void updateTimeline(UUID id, UUID eventId, TimelineRequest request) {
        timelines.findByIdAndEventId(id, eventId).ifPresent(timeline -> {
            if (request.getTitle() != null) timeline.setTitle(request.getTitle());
            if (request.getDescription() != null) timeline.setDescription(request.getDescription());
            if (request.getDueDate() != null) timeline.setDueDate(request.getDueDate());
            if (request.getStatus() != null) timeline.setStatus(request.getStatus());
            if (request.getAssignee() != null) timeline.setAssignee(request.getAssignee());
            if (request.getPriority() != null) timeline.setPriority(request.getPriority());
            if (request.getProgress() != null) timeline.setProgress(request.getProgress());
            if (request.getSortOrder() != null) timeline.setSortOrder(request.getSortOrder());
            timeline.setUpdatedAt(Instant.now());
            timelines.save(timeline);
        });
    }

    @Override
    public void deleteChild(String table, UUID id, UUID eventId) {
        switch (table) {
            case "event_schedules" -> schedules.findByIdAndEventId(id, eventId).ifPresent(schedules::delete);
            case "event_timelines" -> timelines.findByIdAndEventId(id, eventId).ifPresent(timelines::delete);
            case "invitations" -> invitations.findByIdAndEventId(id, eventId).ifPresent(invitations::delete);
            default -> throw new IllegalArgumentException("Unsupported child table: " + table);
        }
    }

    @Override
    public List<Map<String, Object>> venues(UUID owner) {
        return venues.findByOrganizerIdOrderByNameAsc(owner).stream().map(this::venueMap).toList();
    }

    @Override
    public Optional<Map<String, Object>> venue(UUID id, UUID owner) {
        return venues.findByIdAndOrganizerId(id, owner).map(this::venueMap);
    }

    @Override
    public UUID insertVenue(UUID owner, VenueRequest request) {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        venues.save(Venue.builder().id(id).organizerId(owner).name(request.getName()).address(request.getAddress())
                .city(request.getCity()).capacity(request.getCapacity()).imageUrl(request.getImageUrl())
                .createdAt(now).updatedAt(now).build());
        return id;
    }

    @Override
    public void updateVenue(UUID id, UUID owner, VenueRequest request) {
        venues.findByIdAndOrganizerId(id, owner).ifPresent(venue -> {
            if (request.getName() != null) venue.setName(request.getName());
            if (request.getAddress() != null) venue.setAddress(request.getAddress());
            if (request.getCity() != null) venue.setCity(request.getCity());
            if (request.getCapacity() != null) venue.setCapacity(request.getCapacity());
            if (request.getImageUrl() != null) venue.setImageUrl(request.getImageUrl());
            venue.setUpdatedAt(Instant.now());
            venues.save(venue);
        });
    }

    @Override
    public void deleteVenue(UUID id, UUID owner) {
        venues.findByIdAndOrganizerId(id, owner).ifPresent(venues::delete);
    }

    @Override
    public List<Map<String, Object>> invitations(UUID eventId) {
        String title = eventTitle(eventId);
        return invitations.findByEventIdOrderByCreatedAtDesc(eventId).stream()
                .map(invitation -> invitationMap(invitation, title)).toList();
    }

    @Override
    @Transactional
    public List<UUID> insertInvites(UUID eventId, UUID owner, InvitationRequest request) {
        Set<String> existing = invitations.findByEventIdOrderByCreatedAtDesc(eventId).stream()
                .map(Invitation::getEmail).collect(java.util.stream.Collectors.toSet());
        List<UUID> ids = new ArrayList<>();
        for (String email : request.getEmails()) {
            if (!existing.add(email)) continue;
            UUID id = UUID.randomUUID();
            invitations.insertInvitation(id, eventId, owner, email, UUID.randomUUID().toString());
            ids.add(id);
        }
        return ids;
    }

    @Override
    public Optional<Map<String, Object>> invite(String token) {
        return invitations.findByToken(token).map(invitation -> invitationMap(invitation, eventTitle(invitation.getEventId())));
    }

    @Override
    public void acceptInvite(UUID id) {
        invitations.accept(id);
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
    public void incrementMetric(UUID eventId, String column) {
        metrics.ensure(eventId);
        switch (column) {
            case "page_views" -> metrics.incrementPageViews(eventId);
            case "ticket_clicks" -> metrics.incrementTicketClicks(eventId);
            case "checkout_count" -> metrics.incrementCheckoutCount(eventId);
            case "completed_count" -> metrics.incrementCompletedCount(eventId);
            case "checked_in_count" -> metrics.incrementCheckedInCount(eventId);
            default -> throw new IllegalArgumentException("Unsupported metric column");
        }
    }

    @Override
    public List<Map<String, Object>> templates(UUID owner) {
        return templates.findByOrganizerIdOrderByCreatedAtDesc(owner).stream().map(this::templateMap).toList();
    }

    @Override
    public UUID insertTemplate(UUID owner, TemplateRequest request, String json1, String json2, String json3) {
        UUID id = UUID.randomUUID();
        templates.insertTemplate(id, owner, request.getName(), request.getDescription(), request.getCategory(),
                request.getVenue(), request.getAddress(), request.getCity(), request.getBannerUrl(),
                pgArray(request.getTags()), json1, json2, json3);
        return id;
    }

    @Override
    public Optional<Map<String, Object>> review(UUID eventId, UUID userId) {
        return reviews.findByEventIdAndUserId(eventId, userId)
                .map(review -> reviewMap(review, eventTitle(eventId)));
    }

    @Override
    public List<Map<String, Object>> reviews(UUID userId) {
        return reviews.findByUserIdOrderByCreatedAtDesc(userId).stream()
                .map(review -> reviewMap(review, eventTitle(review.getEventId()))).toList();
    }

    @Override
    public List<Map<String, Object>> eventReviews(UUID eventId) {
        String title = eventTitle(eventId);
        return reviews.findByEventIdAndPublicReviewTrueOrderByCreatedAtDesc(eventId).stream()
                .map(review -> reviewMap(review, title)).toList();
    }

    @Override
    public UUID upsertReview(UUID userId, ReviewRequest request) {
        UUID id = reviews.findByEventIdAndUserId(request.getEventId(), userId)
                .map(Review::getId).orElse(UUID.randomUUID());
        reviews.upsertReview(id, request.getEventId(), userId, request.getRating(), request.getComment());
        return id;
    }

    @Override
    public List<Map<String, Object>> adminEvents(String status) {
        return events.searchEvents(null, null, null, status, null, null, null, null, null).stream()
                .filter(event -> event.getStatus() != EventStatus.DRAFT || event.isPendingApproval())
                .map(this::eventMap).toList();
    }

    @Override
    public void adminState(UUID id, String state) {
        if ("APPROVE".equals(state)) state(id, null, true, false, null);
        else state(id, "CANCELLED", false, false, null);
    }

    @Override
    public com.prestigeplanner.event.dto.response.EventMetricResponse metric(UUID id) {
        metrics.ensure(id);
        EventOwnedMetrics metric = metrics.findById(id).orElseThrow();
        com.prestigeplanner.event.dto.response.EventMetricResponse response =
                new com.prestigeplanner.event.dto.response.EventMetricResponse();
        response.setEventId(id);
        response.setPageViews(metric.getPageViews());
        response.setTicketClicks(metric.getTicketClicks());
        response.setCheckoutCount(metric.getCheckoutCount());
        response.setCompletedCount(metric.getCompletedCount());
        response.setCheckedInCount(metric.getCheckedInCount());
        return response;
    }

    @Override
    public void saveSetting(String key, String value, String valueType, UUID updatedBy) {
        EventSetting setting = settings.findById(key).orElseGet(() -> EventSetting.builder().key(key).build());
        setting.setValue(value);
        setting.setValueType(valueType);
        setting.setUpdatedBy(updatedBy);
        setting.setUpdatedAt(Instant.now());
        settings.save(setting);
    }

    @Override
    public List<Map<String, Object>> settings() {
        return settings.findAll(org.springframework.data.domain.Sort.by("key")).stream().map(this::settingMap).toList();
    }

    private String eventTitle(UUID eventId) {
        return events.findById(eventId).map(Event::getTitle).orElse(null);
    }

    private Map<String, Object> eventMap(Event event) {
        Map<String, Object> map = new LinkedHashMap<>();
        put(map, "id", event.getId()); put(map, "organizer_id", event.getOrganizerId()); put(map, "title", event.getTitle());
        put(map, "slug", event.getSlug()); put(map, "description", event.getDescription()); put(map, "short_desc", event.getShortDescription());
        put(map, "category", enumName(event.getCategory())); put(map, "status", enumName(event.getStatus())); put(map, "is_approved", event.isApproved());
        put(map, "is_pending_approval", event.isPendingApproval()); put(map, "is_sales_active", event.isSalesActive());
        put(map, "banner_url", event.getBannerUrl()); put(map, "thumbnail_url", event.getThumbnailUrl()); put(map, "venue", event.getVenue());
        put(map, "address", event.getAddress()); put(map, "city", event.getCity()); put(map, "latitude", event.getLatitude());
        put(map, "longitude", event.getLongitude()); put(map, "timezone", event.getTimezone()); put(map, "start_date", event.getStartDate());
        put(map, "end_date", event.getEndDate()); put(map, "registration_deadline", event.getRegistrationDeadline());
        put(map, "max_attendees", event.getMaxAttendees()); put(map, "current_attendees", event.getCurrentAttendees());
        put(map, "is_featured", event.isFeatured()); put(map, "tags", event.getTags() == null ? new String[0] : event.getTags().toArray(String[]::new));
        put(map, "published_at", event.getPublishedAt()); put(map, "created_at", event.getCreatedAt()); put(map, "updated_at", event.getUpdatedAt());
        return map;
    }

    private Map<String, Object> scheduleMap(EventSchedule schedule) {
        Map<String, Object> map = new LinkedHashMap<>();
        put(map, "id", schedule.getId()); put(map, "event_id", schedule.getEventId()); put(map, "title", schedule.getTitle());
        put(map, "description", schedule.getDescription()); put(map, "start_time", schedule.getStartTime()); put(map, "end_time", schedule.getEndTime());
        put(map, "speaker", schedule.getSpeaker()); put(map, "location", schedule.getLocation()); put(map, "icon", schedule.getIcon());
        put(map, "sort_order", schedule.getSortOrder()); put(map, "created_at", schedule.getCreatedAt()); put(map, "updated_at", schedule.getUpdatedAt());
        return map;
    }

    private Map<String, Object> timelineMap(EventTimeline timeline) {
        Map<String, Object> map = new LinkedHashMap<>();
        put(map, "id", timeline.getId()); put(map, "event_id", timeline.getEventId()); put(map, "title", timeline.getTitle());
        put(map, "description", timeline.getDescription()); put(map, "due_date", timeline.getDueDate()); put(map, "status", timeline.getStatus());
        put(map, "assignee", timeline.getAssignee()); put(map, "priority", timeline.getPriority()); put(map, "progress", timeline.getProgress());
        put(map, "sort_order", timeline.getSortOrder()); put(map, "created_at", timeline.getCreatedAt()); put(map, "updated_at", timeline.getUpdatedAt());
        return map;
    }

    private Map<String, Object> venueMap(Venue venue) {
        Map<String, Object> map = new LinkedHashMap<>();
        put(map, "id", venue.getId()); put(map, "organizer_id", venue.getOrganizerId()); put(map, "name", venue.getName());
        put(map, "address", venue.getAddress()); put(map, "city", venue.getCity()); put(map, "capacity", venue.getCapacity());
        put(map, "image_url", venue.getImageUrl()); put(map, "created_at", venue.getCreatedAt()); put(map, "updated_at", venue.getUpdatedAt());
        return map;
    }

    private Map<String, Object> invitationMap(Invitation invitation, String eventTitle) {
        Map<String, Object> map = new LinkedHashMap<>();
        put(map, "id", invitation.getId()); put(map, "event_id", invitation.getEventId()); put(map, "event_title", eventTitle);
        put(map, "invited_by", invitation.getInvitedBy()); put(map, "email", invitation.getEmail()); put(map, "token", invitation.getToken());
        put(map, "status", enumName(invitation.getStatus())); put(map, "sent_at", invitation.getSentAt()); put(map, "responded_at", invitation.getRespondedAt());
        put(map, "created_at", invitation.getCreatedAt()); put(map, "updated_at", invitation.getUpdatedAt());
        return map;
    }

    private Map<String, Object> templateMap(EventTemplate template) {
        Map<String, Object> map = new LinkedHashMap<>();
        put(map, "id", template.getId()); put(map, "organizer_id", template.getOrganizerId()); put(map, "name", template.getName());
        put(map, "description", template.getDescription()); put(map, "category", enumName(template.getCategory())); put(map, "venue", template.getVenue());
        put(map, "address", template.getAddress()); put(map, "city", template.getCity()); put(map, "banner_url", template.getBannerUrl());
        put(map, "tags", template.getTags() == null ? new String[0] : template.getTags().toArray(String[]::new));
        put(map, "ticket_types_json", template.getTicketTypes()); put(map, "schedules_json", template.getSchedules());
        put(map, "timelines_json", template.getTimelines()); put(map, "created_at", template.getCreatedAt()); put(map, "updated_at", template.getUpdatedAt());
        return map;
    }

    private Map<String, Object> reviewMap(Review review, String eventTitle) {
        Map<String, Object> map = new LinkedHashMap<>();
        put(map, "id", review.getId()); put(map, "event_id", review.getEventId()); put(map, "user_id", review.getUserId());
        put(map, "event_title", eventTitle); put(map, "event_banner_url", events.findById(review.getEventId()).map(Event::getBannerUrl).orElse(null));
        put(map, "rating", review.getRating()); put(map, "comment", review.getComment()); put(map, "is_public", review.isPublicReview());
        put(map, "created_at", review.getCreatedAt()); put(map, "updated_at", review.getUpdatedAt());
        return map;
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

    private Map<String, Object> ticketMap(EventTicketTypeProjection projection) {
        Map<String, Object> map = new LinkedHashMap<>();
        put(map, "id", projection.getId()); put(map, "event_id", projection.getEventId()); put(map, "name", projection.getName());
        put(map, "description", projection.getDescription()); put(map, "price", projection.getPrice()); put(map, "total_quantity", projection.getTotalQuantity());
        put(map, "sold_quantity", projection.getSoldQuantity()); put(map, "max_per_order", projection.getMaxPerOrder());
        put(map, "sale_start_date", projection.getSaleStartDate()); put(map, "sale_end_date", projection.getSaleEndDate());
        put(map, "is_active", projection.isActive());
        put(map, "source_event_id", projection.getSourceEventId()); put(map, "updated_at", projection.getUpdatedAt());
        return map;
    }

    private Map<String, Object> settingMap(EventSetting setting) {
        Map<String, Object> map = new LinkedHashMap<>();
        put(map, "setting_key", setting.getKey()); put(map, "setting_value", setting.getValue()); put(map, "value_type", setting.getValueType());
        put(map, "updated_at", setting.getUpdatedAt()); put(map, "updated_by", setting.getUpdatedBy());
        return map;
    }

    private static void put(Map<String, Object> map, String key, Object value) { map.put(key, value); }
    private static String enumName(Enum<?> value) { return value == null ? null : value.name(); }
    private static String category(String value) { return value == null || value.isBlank() ? "OTHER" : value.toUpperCase(Locale.ROOT); }
    private static String nullableCategory(String value) { return value == null || value.isBlank() ? null : value.toUpperCase(Locale.ROOT); }
    private static String timezone(String value) { return value == null || value.isBlank() ? "UTC" : value; }
    private static String pgArray(List<String> values) {
        if (values == null || values.isEmpty()) return "{}";
        return "{" + values.stream().map(v -> "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"").collect(java.util.stream.Collectors.joining(",")) + "}";
    }
    private static String nullablePgArray(List<String> values) { return values == null ? null : pgArray(values); }
    private static int value(Integer value) { return value == null ? 0 : value; }
    private static String defaultText(String value, String fallback) { return value == null || value.isBlank() ? fallback : value; }
    private static <T> T defaultValue(T value, T fallback) { return value == null ? fallback : value; }
}
