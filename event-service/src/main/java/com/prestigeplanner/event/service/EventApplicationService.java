package com.prestigeplanner.event.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.event.client.TicketCatalogPort;
import com.prestigeplanner.event.client.TicketCatalogSnapshot;
import com.prestigeplanner.event.config.CorrelationContext;
import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.dto.response.*;
import com.prestigeplanner.event.kafka.event.*;
import com.prestigeplanner.event.repository.EventRepository;
import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

@Slf4j
@Service
public class EventApplicationService {
    private final EventRepository repo;
    private final ObjectMapper json;
    private final TicketCatalogPort ticketCatalog;
    private final String frontendUrl;

    public EventApplicationService(
            EventRepository repo,
            ObjectMapper json,
            TicketCatalogPort ticketCatalog,
            @Value("${prestigeplanner.event.frontend-url:http://localhost:5173}") String frontendUrl) {
        this.repo = repo;
        this.json = json;
        this.ticketCatalog = ticketCatalog;
        this.frontendUrl = frontendUrl;
    }

    public List<EventSummaryResponse> publicEvents(EventFilterRequest f) {
        if (f == null) f = new EventFilterRequest();
        f.setStatus("PUBLISHED");
        f.setEndDateFrom(Instant.now());
        return repo.events(null, null, f).stream().map(this::summary).toList();
    }

    public EventPageResponse publicPage(EventFilterRequest f, int page, int size) {
        List<EventSummaryResponse> all = publicEvents(f);
        int from = Math.max(0, page) * Math.max(1, size),
                to = Math.min(all.size(), from + Math.max(1, size));
        EventPageResponse p = new EventPageResponse();
        p.setContent(from >= all.size() ? List.of() : all.subList(from, to));
        p.setNumber(Math.max(0, page));
        p.setSize(Math.max(1, size));
        p.setTotalElements(all.size());
        p.setTotalPages((int) Math.ceil(all.size() / (double) p.getSize()));
        return p;
    }

    public List<EventSummaryResponse> featured() {
        EventFilterRequest f = new EventFilterRequest();
        f.setStatus("PUBLISHED");
        f.setIsFeatured(true);
        return publicEvents(f).stream().limit(2).toList();
    }

    public List<EventSummaryResponse> upcoming() {
        EventFilterRequest f = new EventFilterRequest();
        f.setStatus("PUBLISHED");
        return repo.events(null, null, f).stream()
                .sorted(Comparator.comparing(x -> instant(x, "start_date")))
                .limit(10)
                .map(this::summary)
                .toList();
    }

    public EventDetailResponse publicDetail(String slug) {
        return detail(
                repo.bySlug(slug)
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.NOT_FOUND,
                                                "Event not found with slug: " + slug)));
    }

    public List<ScheduleResponse> schedules(UUID id) {
        ensurePublicEvent(id);
        return repo.schedules(id).stream().map(this::schedule).toList();
    }

    public List<ScheduleResponse> ownerSchedules(UUID id, UUID owner) {
        ensureOwner(id, owner);
        return repo.schedules(id).stream().map(this::schedule).toList();
    }

    public List<TimelineResponse> timelines(UUID id) {
        ensurePublicEvent(id);
        return repo.timelines(id).stream().map(this::timeline).toList();
    }

    public List<TimelineResponse> organizerTimelines(UUID id, UUID owner) {
        ensureOwner(id, owner);
        return repo.timelines(id).stream().map(this::timeline).toList();
    }

    public List<EventSummaryResponse> ownerEvents(UUID owner) {
        return repo.events(owner.toString(), null, null).stream().map(this::summary).toList();
    }

    public EventResponse ownerEvent(UUID id, UUID owner) {
        return response(ensureOwner(id, owner));
    }

    @Transactional
    public EventResponse create(UUID owner, CreateEventRequest r) {
        validateDates(r.getStartDate(), r.getEndDate());
        String slug = slug(r.getTitle());
        if ((r.getShortDesc() == null || r.getShortDesc().isBlank()) && r.getDescription() != null && !r.getDescription().isBlank()) {
            String desc = r.getDescription().trim();
            r.setShortDesc(desc.length() <= 150 ? desc : desc.substring(0, 150));
        }
        UUID id = repo.insertEvent(owner, r, slug);
        emit("EventCreated", id, new EventCreatedEvent(id, owner));
        return response(repo.byId(id).orElseThrow());
    }

    @Transactional
    public EventResponse update(UUID id, UUID owner, UpdateEventRequest r) {
        Map<String, Object> current = ensureOwner(id, owner);
        Instant start =
                r.getStartDate() == null ? instant(current, "start_date") : r.getStartDate();
        Instant end = r.getEndDate() == null ? instant(current, "end_date") : r.getEndDate();
        validateDates(start, end);
        if ((r.getShortDesc() == null || r.getShortDesc().isBlank()) && r.getDescription() != null && !r.getDescription().isBlank()) {
            String desc = r.getDescription().trim();
            r.setShortDesc(desc.length() <= 150 ? desc : desc.substring(0, 150));
        }
        String slug = r.getTitle() == null ? null : slug(r.getTitle());
        repo.updateEvent(id, r, slug);
        return response(ensureOwner(id, owner));
    }

    @Transactional
    public void delete(UUID id, UUID owner) {
        Map<String, Object> e = ensureOwner(id, owner);
        String s = str(e, "status");
        if (!"DRAFT".equals(s) && !"CANCELLED".equals(s))
            throw bad(
                    "Cannot delete event with status "
                            + s
                            + ". Only DRAFT or CANCELLED events can be deleted.");
        repo.deleteEvent(id);
    }

    @Transactional
    public EventResponse submit(UUID id, UUID owner) {
        Map<String, Object> e = ensureOwner(id, owner);
        if (!"DRAFT".equals(str(e, "status")))
            throw conflict("Only DRAFT events can be submitted for approval");
        if (bool(e, "is_approved")) throw conflict("Event is already approved");
        if (bool(e, "is_pending_approval")) throw conflict("Event approval is already pending");
        repo.state(id, null, null, true, null);
        emit("EventApprovalRequested", id, new EventApprovalRequestedEvent(id, owner));
        return response(repo.byId(id).orElseThrow());
    }

    @Transactional
    public EventResponse publish(UUID id, UUID owner) {
        Map<String, Object> e = ensureOwner(id, owner);
        String status = str(e, "status");
        if ("PUBLISHED".equals(status)) throw conflict("Event is already published");
        if (!"DRAFT".equals(status)) throw conflict("Only DRAFT events can be published");
        if (!bool(e, "is_approved"))
            throw conflict("Event is not approved. Cannot open ticket sales.");
        validateDates(instant(e, "start_date"), instant(e, "end_date"));
        repo.replaceTicketProjections(id, ticketCatalog.ensureTicketCatalog(id, owner));
        repo.state(id, "PUBLISHED", null, false, null);
        emit("EventPublished", id, new EventPublishedEvent(id, owner));
        return response(repo.byId(id).orElseThrow());
    }

    @Transactional
    public EventResponse toggleSales(UUID id, UUID owner) {
        Map<String, Object> e = ensureOwner(id, owner);
        if (!"PUBLISHED".equals(str(e, "status")))
            throw bad("Only published events can pause/resume sales.");
        repo.state(id, null, null, null, !bool(e, "is_sales_active"));
        return response(repo.byId(id).orElseThrow());
    }

    public List<VenueResponse> venues(UUID owner) {
        return repo.venues(owner).stream().map(this::venue).toList();
    }

    public VenueResponse createVenue(UUID o, VenueRequest r) {
        if (blank(r.getName())
                || blank(r.getAddress())
                || blank(r.getCity())
                || r.getCapacity() == null
                || r.getCapacity() <= 0)
            throw bad("Venue name, address, city and positive capacity are required");
        UUID id = repo.insertVenue(o, r);
        return venue(repo.venue(id, o).orElseThrow());
    }

    public VenueResponse updateVenue(UUID id, UUID o, VenueRequest r) {
        if (repo.venue(id, o).isEmpty()) throw notFound("Venue", id);
        repo.updateVenue(id, o, r);
        return venue(repo.venue(id, o).orElseThrow());
    }

    public void deleteVenue(UUID id, UUID o) {
        if (repo.venue(id, o).isEmpty()) throw notFound("Venue", id);
        repo.deleteVenue(id, o);
    }

    public ScheduleResponse createSchedule(UUID eid, UUID o, ScheduleRequest r) {
        ensureOwner(eid, o);
        if (blank(r.getTitle())) throw bad("Schedule title is required");
        validateDates(r.getStartTime(), r.getEndTime());
        UUID id = repo.insertSchedule(eid, r);
        return schedule(repo.child("event_schedules", id, eid).orElseThrow());
    }

    public ScheduleResponse updateSchedule(UUID eid, UUID id, UUID o, ScheduleRequest r) {
        ensureOwner(eid, o);
        Map<String, Object> current =
                repo.child("event_schedules", id, eid).orElseThrow(() -> notFound("Schedule", id));
        validateDates(
                r.getStartTime() == null ? instant(current, "start_time") : r.getStartTime(),
                r.getEndTime() == null ? instant(current, "end_time") : r.getEndTime());
        repo.updateSchedule(id, eid, r);
        return schedule(repo.child("event_schedules", id, eid).orElseThrow());
    }

    public void deleteSchedule(UUID eid, UUID id, UUID o) {
        ensureOwner(eid, o);
        if (repo.child("event_schedules", id, eid).isEmpty()) throw notFound("Schedule", id);
        repo.deleteChild("event_schedules", id, eid);
    }

    public TimelineResponse createTimeline(UUID eid, UUID o, TimelineRequest r) {
        ensureOwner(eid, o);
        if (blank(r.getTitle()) || r.getDueDate() == null)
            throw bad("Timeline title and dueDate are required");
        UUID id = repo.insertTimeline(eid, r);
        return timeline(repo.child("event_timelines", id, eid).orElseThrow());
    }

    public TimelineResponse updateTimeline(UUID eid, UUID id, UUID o, TimelineRequest r) {
        ensureOwner(eid, o);
        if (repo.child("event_timelines", id, eid).isEmpty()) throw notFound("Timeline", id);
        repo.updateTimeline(id, eid, r);
        return timeline(repo.child("event_timelines", id, eid).orElseThrow());
    }

    public void deleteTimeline(UUID eid, UUID id, UUID o) {
        ensureOwner(eid, o);
        if (repo.child("event_timelines", id, eid).isEmpty()) throw notFound("Timeline", id);
        repo.deleteChild("event_timelines", id, eid);
    }

    public List<InvitationResponse> invitations(UUID eid, UUID o) {
        ensureOwner(eid, o);
        return repo.invitations(eid).stream().map(this::invite).toList();
    }

    @Transactional
    public List<InvitationResponse> createInvitations(UUID eid, UUID o, InvitationRequest r) {
        ensureOwner(eid, o);
        if (r.getEmails() == null || r.getEmails().isEmpty())
            throw bad("At least one invitation email is required");
        Map<String, Object> e = repo.byId(eid).orElseThrow();
        return repo.insertInvites(eid, o, r).stream()
                .map(id -> {
                    Map<String, Object> invitation = repo.child("invitations", id, eid).orElseThrow();
                    String token = String.valueOf(invitation.get("token"));
                    var payload = new InvitationCreatedEvent(
                            id,
                            token,
                            new InvitationCreatedEvent.Invitee(String.valueOf(invitation.get("email"))),
                            new InvitationCreatedEvent.Organizer(o),
                            new InvitationCreatedEvent.EventSnapshot(
                                    eid,
                                    str(e, "title"),
                                    instant(e, "start_date"),
                                    str(e, "venue"),
                                    str(e, "address")),
                            frontendUrl + "/invitations/" + token);
                    emit("invitation.created", id, payload);
                    return invite(invitation);
                })
                .toList();
    }

    public InvitationResponse accept(String token) {
        Map<String, Object> i =
                repo.invite(token)
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.NOT_FOUND, "Invitation not found"));
        if (!"ACCEPTED".equals(str(i, "status"))) repo.acceptInvite((UUID) i.get("id"));
        return invite(repo.invite(token).orElseThrow());
    }

    public List<TemplateResponse> templates(UUID o) {
        return repo.templates(o).stream().map(this::template).toList();
    }

    public TemplateResponse createTemplate(UUID o, TemplateRequest r) {
        try {
            UUID id =
                    repo.insertTemplate(
                            o,
                            r,
                            node(r.getTicketTypes()),
                            node(r.getSchedules()),
                            node(r.getTimelines()));
            return template(
                    repo.templates(o).stream()
                            .filter(x -> id.equals(x.get("id")))
                            .findFirst()
                            .orElseThrow());
        } catch (Exception e) {
            throw bad("Invalid template payload");
        }
    }

    public List<ReviewResponse> reviews(UUID uid) {
        return repo.reviews(uid).stream().map(this::review).toList();
    }

    public List<ReviewResponse> eventReviews(UUID eventId) {
        ensureEvent(eventId);
        return repo.eventReviews(eventId).stream().map(this::review).toList();
    }

    public ReviewResponse review(UUID uid, ReviewRequest r) {
        if (r.getEventId() == null) throw bad("eventId is required");
        if (r.getRating() == null
                || r.getRating().compareTo(BigDecimal.ONE) < 0
                || r.getRating().compareTo(BigDecimal.valueOf(5)) > 0)
            throw bad("Rating must be between 1.0 and 5.0");
        ensureEvent(r.getEventId());
        repo.upsertReview(uid, r);
        return review(repo.review(r.getEventId(), uid).orElseThrow());
    }

    public List<EventResponse> adminEvents(String status) {
        repo.completeElapsedEvents(Instant.now());
        return repo.adminEvents(status).stream().map(this::response).toList();
    }

    @Transactional
    public void adminApprove(UUID id) {
        Map<String, Object> e =
                repo.byId(id)
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.NOT_FOUND,
                                                "Event not found with id: " + id));
        if (!bool(e, "is_pending_approval"))
            throw conflict("Only events pending approval can be approved");
        if (bool(e, "is_approved")) return;
        repo.adminState(id, "APPROVE");
        emit("EventApproved", id, new EventApprovedEvent(id, uuid(e.get("organizer_id"))));
    }

    @Transactional
    public void adminReject(UUID id) {
        Map<String, Object> e =
                repo.byId(id)
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.NOT_FOUND,
                                                "Event not found with id: " + id));
        if (!bool(e, "is_pending_approval"))
            throw conflict("Only events pending approval can be rejected");
        repo.adminState(id, "SUSPEND");
        emit(
                "EventCancelled",
                id,
                new EventCancelledEvent(id, uuid(e.get("organizer_id")), "admin_reject"));
    }

    @Transactional
    public void adminSuspend(UUID id) {
        Map<String, Object> e =
                repo.byId(id)
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.NOT_FOUND,
                                                "Event not found with id: " + id));
        if ("CANCELLED".equals(str(e, "status"))) return;
        if (bool(e, "is_pending_approval")) {
            adminReject(id);
            return;
        }
        repo.adminState(id, "SUSPEND");
        emit(
                "EventCancelled",
                id,
                new EventCancelledEvent(id, uuid(e.get("organizer_id")), "admin_suspend"));
    }

    @Transactional
    public void adminBulk(List<UUID> ids, boolean approve) {
        if (ids == null) return;
        ids.forEach(
                x -> {
                    if (approve) adminApprove(x);
                    else {
                        Map<String, Object> event = repo.byId(x).orElseThrow();
                        if (bool(event, "is_pending_approval")) adminReject(x);
                        else adminSuspend(x);
                    }
                });
    }

    public EventMetricResponse metric(UUID id, UUID owner) {
        ensureOwner(id, owner);
        return repo.metric(id);
    }

    public List<EventSettingResponse> settings() {
        return repo.settings().stream()
                .map(
                        x ->
                                new EventSettingResponse(
                                        str(x, "setting_key"),
                                        str(x, "setting_value"),
                                        str(x, "value_type")))
                .toList();
    }

    public void setting(UUID user, String k, String v, String type) {
        if (k == null || !k.startsWith("event."))
            throw bad("Only event namespace settings are owned here");
        if (v == null) throw bad("settingValue is required");
        repo.saveSetting(k, v, type == null ? "string" : type, user);
    }

    private Map<String, Object> ensureOwner(UUID id, UUID o) {
        return repo.byOwner(id, o)
                .orElseThrow(
                        () ->
                                new ResponseStatusException(
                                        HttpStatus.NOT_FOUND, "Event not found with id: " + id));
    }

    private void ensureEvent(UUID id) {
        if (repo.byId(id).isEmpty())
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "Event not found with id: " + id);
    }

    private void ensurePublicEvent(UUID id) {
        if (repo.publicById(id).isEmpty())
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "Published event not found with id: " + id);
    }

    private ResponseStatusException notFound(String resource, UUID id) {
        return new ResponseStatusException(
                HttpStatus.NOT_FOUND, resource + " not found with id: " + id);
    }

    private EventResponse response(Map<String, Object> e) {
        EventResponse x = new EventResponse();
        copy(x, e);
        x.setOrganizerId((UUID) e.get("organizer_id"));
        x.setOrganizerEmail(null);
        x.setOrganizerName(null);
        x.setDescription(str(e, "description"));
        x.setAddress(str(e, "address"));
        x.setLatitude(dbl(e, "latitude"));
        x.setLongitude(dbl(e, "longitude"));
        x.setRegistrationDeadline(instant(e, "registration_deadline"));
        x.setUpdatedAt(instant(e, "updated_at"));
        x.setIsFeatured(bool(e, "is_featured"));
        x.setTags(tags(e.get("tags")));
        x.setTimezone(str(e, "timezone"));
        x.setTicketTypes(ticketTypes(x.getId()));
        applyTicketTotals(x, x.getTicketTypes());
        return x;
    }

    private TicketTypeResponse ticket(Map<String, Object> e) {
        TicketTypeResponse x = new TicketTypeResponse();
        x.setId((UUID) e.get("id"));
        x.setName(str(e, "name"));
        x.setDescription(str(e, "description"));
        x.setPrice((BigDecimal) e.get("price"));
        x.setTotalQuantity(num(e, "total_quantity"));
        x.setSoldQuantity(num(e, "sold_quantity"));
        x.setMaxPerOrder(num(e, "max_per_order"));
        x.setSaleStartDate(instant(e, "sale_start_date"));
        x.setSaleEndDate(instant(e, "sale_end_date"));
        x.setIsActive(bool(e, "is_active"));
        return x;
    }

    private EventDetailResponse detail(Map<String, Object> e) {
        EventDetailResponse x = new EventDetailResponse();
        EventResponse b = response(e);
        x.setId(b.getId());
        x.setTitle(b.getTitle());
        x.setSlug(b.getSlug());
        x.setDescription(b.getDescription());
        x.setShortDesc(b.getShortDesc());
        x.setCategory(b.getCategory());
        x.setStatus(b.getStatus());
        x.setIsApproved(b.getIsApproved());
        x.setIsPendingApproval(b.getIsPendingApproval());
        x.setIsSalesActive(b.getIsSalesActive());
        x.setBannerUrl(b.getBannerUrl());
        x.setThumbnailUrl(b.getThumbnailUrl());
        x.setVenue(b.getVenue());
        x.setAddress(b.getAddress());
        x.setCity(b.getCity());
        x.setLatitude(b.getLatitude());
        x.setLongitude(b.getLongitude());
        x.setTimezone(b.getTimezone());
        x.setStartDate(b.getStartDate());
        x.setEndDate(b.getEndDate());
        x.setRegistrationDeadline(b.getRegistrationDeadline());
        x.setMaxAttendees(b.getMaxAttendees());
        x.setCurrentAttendees(b.getCurrentAttendees());
        x.setIsFeatured(b.getIsFeatured());
        x.setTags(b.getTags());
        x.setPublishedAt(b.getPublishedAt());
        x.setCreatedAt(b.getCreatedAt());
        x.setUpdatedAt(b.getUpdatedAt());
        x.setTicketTypes(b.getTicketTypes());
        x.setRevenue(b.getRevenue());
        x.setOrganizer(new OrganizerResponse());
        x.getOrganizer().setId((UUID) e.get("organizer_id"));
        return x;
    }

    private EventSummaryResponse summary(Map<String, Object> e) {
        EventSummaryResponse x = new EventSummaryResponse();
        copy(x, e);
        applyTicketTotals(x, ticketTypes(x.getId()));
        return x;
    }

    private void copy(EventSummaryResponse x, Map<String, Object> e) {
        x.setId((UUID) e.get("id"));
        x.setTitle(str(e, "title"));
        x.setSlug(str(e, "slug"));
        x.setShortDesc(str(e, "short_desc"));
        x.setCategory(str(e, "category"));
        x.setStatus(str(e, "status"));
        x.setIsApproved(bool(e, "is_approved"));
        x.setIsPendingApproval(bool(e, "is_pending_approval"));
        x.setIsSalesActive(bool(e, "is_sales_active"));
        x.setBannerUrl(str(e, "banner_url"));
        x.setThumbnailUrl(str(e, "thumbnail_url"));
        x.setVenue(str(e, "venue"));
        x.setCity(str(e, "city"));
        x.setStartDate(instant(e, "start_date"));
        x.setEndDate(instant(e, "end_date"));
        x.setCurrentAttendees(((Number) e.getOrDefault("current_attendees", 0)).intValue());
        x.setMaxAttendees(num(e, "max_attendees"));
        x.setPublishedAt(instant(e, "published_at"));
        x.setCreatedAt(instant(e, "created_at"));
        x.setRevenue(BigDecimal.ZERO);
    }

    private List<TicketTypeResponse> ticketTypes(UUID eventId) {
        try {
            List<TicketCatalogSnapshot> live = ticketCatalog.snapshots(eventId);
            // An empty reply is a degraded read, not a catalogue. ticket-service seeds a
            // "Standard" type for every event, so a published event never legitimately has
            // none - while replaceTicketProjections() reads an empty list as "delete every
            // stored row". Refreshing with it let a plain event GET wipe the projection, and
            // with it the sale window and is_active flags bookingAvailability() relies on.
            if (!live.isEmpty()) repo.replaceTicketProjections(eventId, live);
        } catch (RuntimeException ex) {
            // Serving the stored projection is the intended fallback when ticket-service is
            // unreachable, but staying silent here hides genuine contract breakage - exactly
            // how the isActive/active mismatch went unnoticed.
            log.warn(
                    "Serving stored ticket projection for event {} because the live catalog read failed: {}",
                    eventId,
                    ex.toString());
        }
        return repo.projections(eventId).stream().map(this::ticket).toList();
    }

    private void applyTicketTotals(EventSummaryResponse event, List<TicketTypeResponse> tickets) {
        event.setCurrentAttendees(
                tickets.stream()
                                .filter(t -> t.getSoldQuantity() != null)
                                .mapToInt(t -> t.getSoldQuantity())
                                .sum()
                        + repo.acceptedInvitationCount(event.getId()));
        event.setRevenue(
                tickets.stream()
                        .filter(t -> t.getPrice() != null && t.getSoldQuantity() != null)
                        .map(t -> t.getPrice().multiply(BigDecimal.valueOf(t.getSoldQuantity())))
                        .reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    private ScheduleResponse schedule(Map<String, Object> e) {
        ScheduleResponse x = new ScheduleResponse();
        x.setId((UUID) e.get("id"));
        x.setEventId((UUID) e.get("event_id"));
        x.setTitle(str(e, "title"));
        x.setDescription(str(e, "description"));
        x.setStartTime(instant(e, "start_time"));
        x.setEndTime(instant(e, "end_time"));
        x.setSpeaker(str(e, "speaker"));
        x.setLocation(str(e, "location"));
        x.setIcon(str(e, "icon"));
        x.setSortOrder(num(e, "sort_order"));
        x.setCreatedAt(instant(e, "created_at"));
        x.setUpdatedAt(instant(e, "updated_at"));
        return x;
    }

    private TimelineResponse timeline(Map<String, Object> e) {
        TimelineResponse x = new TimelineResponse();
        x.setId((UUID) e.get("id"));
        x.setEventId((UUID) e.get("event_id"));
        x.setTitle(str(e, "title"));
        x.setDescription(str(e, "description"));
        x.setDueDate(instant(e, "due_date"));
        x.setStatus(str(e, "status"));
        x.setAssignee(str(e, "assignee"));
        x.setPriority(str(e, "priority"));
        x.setProgress(num(e, "progress"));
        x.setSortOrder(num(e, "sort_order"));
        x.setCreatedAt(instant(e, "created_at"));
        x.setUpdatedAt(instant(e, "updated_at"));
        return x;
    }

    private VenueResponse venue(Map<String, Object> e) {
        VenueResponse x = new VenueResponse();
        x.setId((UUID) e.get("id"));
        x.setName(str(e, "name"));
        x.setAddress(str(e, "address"));
        x.setCity(str(e, "city"));
        x.setCapacity(num(e, "capacity"));
        x.setImageUrl(str(e, "image_url"));
        x.setCreatedAt(instant(e, "created_at"));
        x.setUpdatedAt(instant(e, "updated_at"));
        return x;
    }

    private InvitationResponse invite(Map<String, Object> e) {
        InvitationResponse x = new InvitationResponse();
        x.setId((UUID) e.get("id"));
        x.setEventId((UUID) e.get("event_id"));
        x.setEventTitle(str(e, "event_title"));
        x.setEmail(str(e, "email"));
        x.setToken(str(e, "token"));
        x.setStatus(str(e, "status"));
        x.setSentAt(instant(e, "sent_at"));
        x.setRespondedAt(instant(e, "responded_at"));
        x.setCreatedAt(instant(e, "created_at"));
        return x;
    }

    private TemplateResponse template(Map<String, Object> e) {
        TemplateResponse x = new TemplateResponse();
        x.setId((UUID) e.get("id"));
        x.setName(str(e, "name"));
        x.setDescription(str(e, "description"));
        x.setCategory(str(e, "category"));
        x.setVenue(str(e, "venue"));
        x.setAddress(str(e, "address"));
        x.setCity(str(e, "city"));
        x.setBannerUrl(str(e, "banner_url"));
        x.setTags(tags(e.get("tags")));
        try {
            x.setTicketTypes(
                    e.get("ticket_types_json") == null
                            ? null
                            : json.readTree(String.valueOf(e.get("ticket_types_json"))));
            x.setSchedules(
                    e.get("schedules_json") == null
                            ? null
                            : json.readTree(String.valueOf(e.get("schedules_json"))));
            x.setTimelines(
                    e.get("timelines_json") == null
                            ? null
                            : json.readTree(String.valueOf(e.get("timelines_json"))));
        } catch (Exception ignored) {
        }
        x.setCreatedAt(instant(e, "created_at"));
        return x;
    }

    private ReviewResponse review(Map<String, Object> e) {
        ReviewResponse x = new ReviewResponse();
        x.setId((UUID) e.get("id"));
        x.setEventId((UUID) e.get("event_id"));
        x.setUserId((UUID) e.get("user_id"));
        x.setEventTitle(str(e, "event_title"));
        x.setEventBannerUrl(str(e, "event_banner_url"));
        x.setRating((BigDecimal) e.get("rating"));
        x.setComment(str(e, "comment"));
        x.setCreatedAt(instant(e, "created_at"));
        return x;
    }

    private String slug(String title) {
        String b =
                title == null
                        ? "event"
                        : title.toLowerCase(Locale.ROOT)
                                .replaceAll("[^a-z0-9\\s-]", "")
                                .replaceAll("\\s+", "-")
                                .replaceAll("-+", "-")
                                .replaceAll("^-|-$", "");
        if (b.isBlank()) b = "event";
        String s = b;
        int i = 1;
        while (repo.slugExists(s)) s = b + "-" + i++;
        return s;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private void validateDates(Instant a, Instant b) {
        if (a == null || b == null) throw bad("Event must have valid start and end dates");
        if (!a.isBefore(b)) throw bad("Start date must be before end date");
    }

    private RuntimeException bad(String x) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, x);
    }

    private RuntimeException conflict(String x) {
        return new ResponseStatusException(HttpStatus.CONFLICT, x);
    }

    private String node(JsonNode n) {
        return n == null ? null : n.toString();
    }

    private void emit(String type, UUID id, Object event) {
        UUID eventId = UUID.randomUUID();
        repo.outbox(
                eventId,
                id,
                type,
                json.convertValue(event, Map.class),
                CorrelationContext.current(),
                "prestige-planner.event.events.v1");
    }

    private static UUID uuid(Object value) {
        return value instanceof UUID id ? id : UUID.fromString(String.valueOf(value));
    }

    private static String str(Map<String, Object> m, String k) {
        Object x = m.get(k);
        return x == null ? null : String.valueOf(x);
    }

    private static boolean bool(Map<String, Object> m, String k) {
        Object x = m.get(k);
        return x instanceof Boolean b ? b : Boolean.parseBoolean(String.valueOf(x));
    }

    private static Integer num(Map<String, Object> m, String k) {
        Object x = m.get(k);
        return x instanceof Number n ? n.intValue() : null;
    }

    private static Double dbl(Map<String, Object> m, String k) {
        Object x = m.get(k);
        return x instanceof Number n ? n.doubleValue() : null;
    }

    private static Instant instant(Map<String, Object> m, String k) {
        Object x = m.get(k);
        if (x instanceof java.sql.Timestamp t) return t.toInstant();
        if (x instanceof java.time.OffsetDateTime o) return o.toInstant();
        return x instanceof Instant i ? i : null;
    }

    private static List<String> tags(Object x) {
        if (x instanceof String[] a) return Arrays.asList(a);
        if (x instanceof java.sql.Array a)
            try {
                return Arrays.asList((String[]) a.getArray());
            } catch (Exception ignored) {
            }
        return List.of();
    }
}
