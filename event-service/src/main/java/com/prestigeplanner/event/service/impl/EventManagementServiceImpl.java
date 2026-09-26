package com.prestigeplanner.event.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.prestigeplanner.event.client.TicketCatalogPort;
import com.prestigeplanner.event.client.TicketCatalogSnapshot;
import com.prestigeplanner.event.config.CorrelationContext;
import com.prestigeplanner.event.dto.request.CreateEventRequest;
import com.prestigeplanner.event.dto.request.UpdateEventRequest;
import com.prestigeplanner.event.dto.response.EventResponse;
import com.prestigeplanner.event.dto.response.EventSummaryResponse;
import com.prestigeplanner.event.dto.response.TicketTypeResponse;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.entity.EventTicketTypeProjection;
import com.prestigeplanner.event.kafka.event.EventApprovalRequestedEvent;
import com.prestigeplanner.event.kafka.event.EventCreatedEvent;
import com.prestigeplanner.event.kafka.event.EventPublishedEvent;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.service.EventManagementService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Owns the command half of the event slice - {@code create}, {@code update}, {@code delete}, the
 * three lifecycle transitions, and the two owner-scoped reads that hand back a full event - against
 * {@link EventRepository}, which returns {@link Event}.
 *
 * <p>The old path ran through {@code EventRepositoryCustomImpl}, where every row was flattened into
 * {@code Map<String, Object>} by {@code eventMap} and every field these guards read was
 * hand-extracted back out again. That is the silent-drop family in one place: {@code is_approved}
 * and {@code is_pending_approval} travelled as {@code Object} and were coerced by
 * {@code Boolean.parseBoolean}, so a missing key read as {@code false} - and a false
 * {@code is_pending_approval} is what tells {@code submit} "not pending yet", which is the
 * permissive answer. The same shape governed {@code status}, where a renamed key read as
 * {@code null} and every {@code "DRAFT".equals(...)} guard silently stopped matching.
 *
 * <p>Nothing here validates the request beyond the dates - a service call skips the DTO's bean
 * validation, so a null title reaches a NOT NULL column and surfaces as a
 * {@code DataIntegrityViolationException}, a 5xx rather than the 400 the web layer would produce.
 *
 * <p>Behaviours preserved as-is, each pinned by the characterization tests:
 * <ul>
 *   <li>{@code update} validates the dates it <em>merges</em> with the stored pair, so a start date
 *       given alone can still be refused for landing after the stored end.
 *   <li>Any title, including an empty one and including the title the event already has, recomputes
 *       the slug - and {@code slugExists} sees the row's own slug, so a no-op rename appends a
 *       suffix and moves the event's public URL.
 *   <li>{@code submit} emits, {@code publish} emits, and {@code toggleSales} emits nothing at all.
 *   <li>{@code publish} refreshes the ticket projection from the live catalogue before it flips the
 *       status, so a failed catalogue read fails the whole call.
 * </ul>
 *
 * <p>The public read paths - {@code page}, {@code featured}, {@code upcoming}, {@code detail} and
 * the two child listings - are deliberately NOT here: they are queries, they stay on the god-class
 * for now, and they are the remaining half of this slice.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EventManagementServiceImpl implements EventManagementService {

    private static final String EVENT_TOPIC = "prestige-planner.event.events.v1";

    private final EventRepository events;
    private final ObjectMapper json;
    private final TicketCatalogPort ticketCatalog;

    @Override
    @Transactional
    public EventResponse create(UUID owner, CreateEventRequest r) {
        validateDates(r.getStartDate(), r.getEndDate());
        String slug = slug(r.getTitle());
        UUID id = events.insertEvent(owner, r, slug);
        emit("EventCreated", id, new EventCreatedEvent(id, owner));
        // Read the row back rather than mapping what was sent: category and timezone are filled in
        // by the repository, and created_at only exists in the stored row.
        return response(events.byId(id).orElseThrow());
    }

    @Override
    @Transactional
    public EventResponse update(UUID id, UUID owner, UpdateEventRequest r) {
        // The stored pair is the other half of the merge, so the check runs on what the row will
        // actually hold - not only on what the request carried.
        Event current = owned(id, owner);
        Instant start = r.getStartDate() == null ? current.getStartDate() : r.getStartDate();
        Instant end = r.getEndDate() == null ? current.getEndDate() : r.getEndDate();
        validateDates(start, end);
        // A title was given, so the slug is recomputed - even when it is the title the event already
        // has. Null is the only value that leaves the slug alone.
        String slug = r.getTitle() == null ? null : slug(r.getTitle());
        events.updateEvent(id, r, slug);
        return response(owned(id, owner));
    }

    @Override
    @Transactional
    public void delete(UUID id, UUID owner) {
        String status = status(owned(id, owner));
        if (!"DRAFT".equals(status) && !"CANCELLED".equals(status))
            throw bad(
                    "Cannot delete event with status "
                            + status
                            + ". Only DRAFT or CANCELLED events can be deleted.");
        events.deleteEvent(id);
    }

    @Override
    @Transactional
    public EventResponse submit(UUID id, UUID owner) {
        Event e = owned(id, owner);
        if (!"DRAFT".equals(status(e)))
            throw conflict("Only DRAFT events can be submitted for approval");
        if (e.isApproved()) throw conflict("Event is already approved");
        if (e.isPendingApproval()) throw conflict("Event approval is already pending");
        // Asks for approval; it does not grant it, so the status stays DRAFT.
        events.state(id, null, null, true, null);
        emit("EventApprovalRequested", id, new EventApprovalRequestedEvent(id, owner));
        return response(events.byId(id).orElseThrow());
    }

    @Override
    @Transactional
    public EventResponse publish(UUID id, UUID owner) {
        Event e = owned(id, owner);
        String status = status(e);
        if ("PUBLISHED".equals(status)) throw conflict("Event is already published");
        if (!"DRAFT".equals(status)) throw conflict("Only DRAFT events can be published");
        if (!e.isApproved()) throw conflict("Event is not approved. Cannot open ticket sales.");
        validateDates(e.getStartDate(), e.getEndDate());
        events.replaceTicketProjections(id, ticketCatalog.ensureTicketCatalog(id, owner));
        events.state(id, "PUBLISHED", null, false, null);
        emit("EventPublished", id, new EventPublishedEvent(id, owner));
        return response(events.byId(id).orElseThrow());
    }

    @Override
    @Transactional
    public EventResponse toggleSales(UUID id, UUID owner) {
        Event e = owned(id, owner);
        if (!"PUBLISHED".equals(status(e)))
            throw bad("Only published events can pause/resume sales.");
        events.state(id, null, null, null, !e.isSalesActive());
        return response(events.byId(id).orElseThrow());
    }

    @Override
    public List<EventSummaryResponse> findByOwner(UUID owner) {
        // Ordering is the repository's: created_at desc.
        return events.events(owner.toString(), null, null).stream().map(this::summary).toList();
    }

    @Override
    public EventResponse findOwned(UUID id, UUID owner) {
        return response(owned(id, owner));
    }

    /** The owner scope: an event that exists but belongs to someone else reads as missing. */
    private Event owned(UUID id, UUID owner) {
        return events.byOwner(id, owner)
                .orElseThrow(
                        () ->
                                new ResponseStatusException(
                                        HttpStatus.NOT_FOUND, "Event not found with id: " + id));
    }

    private EventResponse response(Event e) {
        EventResponse x = new EventResponse();
        copy(x, e);
        x.setOrganizerId(e.getOrganizerId());
        // The row carries no organizer profile, only the id - so the name and the e-mail are not
        // read here rather than being read and dropped.
        x.setOrganizerEmail(null);
        x.setOrganizerName(null);
        x.setDescription(e.getDescription());
        x.setAddress(e.getAddress());
        x.setLatitude(e.getLatitude());
        x.setLongitude(e.getLongitude());
        x.setRegistrationDeadline(e.getRegistrationDeadline());
        x.setUpdatedAt(e.getUpdatedAt());
        x.setIsFeatured(e.isFeatured());
        x.setTags(e.getTags() == null ? List.of() : e.getTags());
        x.setTimezone(e.getTimezone());
        x.setTicketTypes(ticketTypes(x.getId()));
        applyTicketTotals(x, x.getTicketTypes());
        return x;
    }

    private EventSummaryResponse summary(Event e) {
        EventSummaryResponse x = new EventSummaryResponse();
        copy(x, e);
        applyTicketTotals(x, ticketTypes(x.getId()));
        return x;
    }

    private static void copy(EventSummaryResponse x, Event e) {
        x.setId(e.getId());
        x.setTitle(e.getTitle());
        x.setSlug(e.getSlug());
        x.setShortDesc(e.getShortDescription());
        x.setCategory(e.getCategory() == null ? null : e.getCategory().name());
        x.setStatus(status(e));
        x.setIsApproved(e.isApproved());
        x.setIsPendingApproval(e.isPendingApproval());
        x.setIsSalesActive(e.isSalesActive());
        x.setBannerUrl(e.getBannerUrl());
        x.setThumbnailUrl(e.getThumbnailUrl());
        x.setVenue(e.getVenue());
        x.setCity(e.getCity());
        x.setStartDate(e.getStartDate());
        x.setEndDate(e.getEndDate());
        x.setCurrentAttendees(e.getCurrentAttendees());
        x.setMaxAttendees(e.getMaxAttendees());
        x.setPublishedAt(e.getPublishedAt());
        x.setCreatedAt(e.getCreatedAt());
        // Overwritten by applyTicketTotals; set here so a caller that never reaches that line still
        // sees a number rather than null.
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
            if (!live.isEmpty()) events.replaceTicketProjections(eventId, live);
        } catch (RuntimeException ex) {
            // Serving the stored projection is the intended fallback when ticket-service is
            // unreachable, but staying silent here hides genuine contract breakage - exactly
            // how the isActive/active mismatch went unnoticed.
            log.warn(
                    "Serving stored ticket projection for event {} because the live catalog read failed: {}",
                    eventId,
                    ex.toString());
        }
        return events.projections(eventId).stream()
                .map(EventManagementServiceImpl::ticket)
                .toList();
    }

    private void applyTicketTotals(EventSummaryResponse event, List<TicketTypeResponse> tickets) {
        event.setCurrentAttendees(
                tickets.stream()
                                .filter(t -> t.getSoldQuantity() != null)
                                .mapToInt(t -> t.getSoldQuantity())
                                .sum()
                        + events.acceptedInvitationCount(event.getId()));
        event.setRevenue(
                tickets.stream()
                        .filter(t -> t.getPrice() != null && t.getSoldQuantity() != null)
                        .map(t -> t.getPrice().multiply(BigDecimal.valueOf(t.getSoldQuantity())))
                        .reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    private static TicketTypeResponse ticket(EventTicketTypeProjection p) {
        TicketTypeResponse x = new TicketTypeResponse();
        x.setId(p.getId());
        x.setName(p.getName());
        x.setDescription(p.getDescription());
        x.setPrice(p.getPrice());
        x.setTotalQuantity(p.getTotalQuantity());
        x.setSoldQuantity(p.getSoldQuantity());
        x.setMaxPerOrder(p.getMaxPerOrder());
        x.setSaleStartDate(p.getSaleStartDate());
        x.setSaleEndDate(p.getSaleEndDate());
        x.setIsActive(p.isActive());
        return x;
    }

    /** The slug is derived from the title, and the first free suffix wins. */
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
        while (events.slugExists(s)) s = b + "-" + i++;
        return s;
    }

    private static void validateDates(Instant a, Instant b) {
        if (a == null || b == null) throw bad("Event must have valid start and end dates");
        if (!a.isBefore(b)) throw bad("Start date must be before end date");
    }

    private static String status(Event e) {
        return e.getStatus() == null ? null : e.getStatus().name();
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    /**
     * Deliberately duplicated from {@code EventApplicationService} - and from
     * {@code InvitationServiceImpl} and {@code AdminEventServiceImpl}. Every copy must be collapsed
     * into one publisher bean rather than kept in step by hand: that is the remaining phase of this
     * refactor, and until it lands a change to the topic or the envelope has to be made in all of
     * them.
     */
    private void emit(String type, UUID id, Object event) {
        events.outbox(
                UUID.randomUUID(),
                id,
                type,
                json.convertValue(event, Map.class),
                CorrelationContext.current(),
                EVENT_TOPIC);
    }
}
