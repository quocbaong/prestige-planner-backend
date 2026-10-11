package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.client.TicketCatalogPort;
import com.prestigeplanner.event.client.TicketCatalogSnapshot;
import com.prestigeplanner.event.dto.request.CreateEventRequest;
import com.prestigeplanner.event.dto.request.UpdateEventRequest;
import com.prestigeplanner.event.dto.response.EventResponse;
import com.prestigeplanner.event.dto.response.EventSummaryResponse;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.kafka.event.EventApprovalRequestedEvent;
import com.prestigeplanner.event.kafka.event.EventCreatedEvent;
import com.prestigeplanner.event.kafka.event.EventPublishedEvent;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.service.EventManagementService;
import com.prestigeplanner.event.support.EventOutboxWriter;
import com.prestigeplanner.event.support.EventResponseMapper;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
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
 *       the slug. The derivation is pure - the slug is a label, not a key - so the same title always
 *       yields the same slug, and a save that renames nothing leaves the public URL where it was.
 *   <li>{@code submit} emits, {@code publish} emits, and {@code toggleSales} emits nothing at all.
 *   <li>{@code publish} refuses to open sales when the live catalogue is empty, and otherwise
 *       refreshes the ticket projection from it before it flips the status, so a failed catalogue
 *       read fails the whole call.
 * </ul>
 *
 * <p>The response bodies are built by {@link EventResponseMapper}, the single mapper shared with
 * {@code EventQueryServiceImpl} and {@code AdminEventServiceImpl}. The write methods return the
 * read model of what they just wrote - re-read from the row, not mapped from the request, because
 * category and timezone are filled in by the repository.
 *
 * <p>The three emissions go through {@link EventOutboxWriter} rather than a private helper, so the
 * topic and the correlation lookup have one definition instead of one per emitting service.
 */
@Service
@RequiredArgsConstructor
public class EventManagementServiceImpl implements EventManagementService {

    private final EventRepository events;
    private final TicketCatalogPort ticketCatalog;
    private final EventResponseMapper mapper;
    private final EventOutboxWriter outbox;

    @Override
    @Transactional
    public EventResponse create(UUID owner, CreateEventRequest r) {
        if ((r.getShortDesc() == null || r.getShortDesc().isBlank()) && r.getDescription() != null && !r.getDescription().isBlank()) {
            String desc = r.getDescription().trim();
            r.setShortDesc(desc.length() <= 150 ? desc : desc.substring(0, 150));
        }
        validateDates(r.getStartDate(), r.getEndDate());
        String slug = slug(r.getTitle());
        UUID id = events.insertEvent(owner, r, slug);
        outbox.write("EventCreated", id, new EventCreatedEvent(id, owner));
        return mapper.response(events.byId(id).orElseThrow());
    }

    @Override
    @Transactional
    public EventResponse update(UUID id, UUID owner, UpdateEventRequest r) {
        if ((r.getShortDesc() == null || r.getShortDesc().isBlank()) && r.getDescription() != null && !r.getDescription().isBlank()) {
            String desc = r.getDescription().trim();
            r.setShortDesc(desc.length() <= 150 ? desc : desc.substring(0, 150));
        }
        // The stored pair is the other half of the merge, so the check runs on what the row will
        // actually hold - not only on what the request carried.
        Event current = owned(id, owner);
        Instant start = r.getStartDate() == null ? current.getStartDate() : r.getStartDate();
        Instant end = r.getEndDate() == null ? current.getEndDate() : r.getEndDate();
        validateDates(start, end);
        // A title was given, so the slug is recomputed from it - and because the derivation is pure,
        // re-saving the title the event already has lands on the slug it already has. Null is the
        // only value that leaves the slug alone.
        String slug = r.getTitle() == null ? null : slug(r.getTitle());
        events.updateEvent(id, r, slug);
        return mapper.response(owned(id, owner));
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
        outbox.write("EventApprovalRequested", id, new EventApprovalRequestedEvent(id, owner));
        return mapper.response(events.byId(id).orElseThrow());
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
        // Opening sales on a release that has nothing to sell is refused here rather than papered
        // over: the catalogue used to be seeded with a made-up free "Standard" type, which opened a
        // live sale at 0đ on an event whose organizer never named a price.
        List<TicketCatalogSnapshot> catalogue = ticketCatalog.snapshots(id);
        if (catalogue.isEmpty())
            throw conflict("Event has no ticket types. Cannot open ticket sales.");
        events.replaceTicketProjections(id, catalogue);
        events.state(id, "PUBLISHED", null, false, null);
        outbox.write("EventPublished", id, new EventPublishedEvent(id, owner));
        return mapper.response(events.byId(id).orElseThrow());
    }

    @Override
    @Transactional
    public EventResponse toggleSales(UUID id, UUID owner) {
        Event e = owned(id, owner);
        if (!"PUBLISHED".equals(status(e)))
            throw bad("Only published events can pause/resume sales.");
        events.state(id, null, null, null, !e.isSalesActive());
        return mapper.response(events.byId(id).orElseThrow());
    }

    @Override
    public List<EventSummaryResponse> findByOwner(UUID owner) {
        // Ordering is the repository's: created_at desc.
        return events.events(owner.toString(), null, null).stream().map(mapper::summary).toList();
    }

    @Override
    public EventResponse findOwned(UUID id, UUID owner) {
        return mapper.response(owned(id, owner));
    }

    /** The owner scope: an event that exists but belongs to someone else reads as missing. */
    private Event owned(UUID id, UUID owner) {
        return events.byOwner(id, owner)
                .orElseThrow(
                        () ->
                                new ResponseStatusException(
                                        HttpStatus.NOT_FOUND, "Event not found with id: " + id));
    }

    /**
     * The slug is a label derived from the title for reading, not the event's identity - that is
     * the id. Nothing looks an event up by slug any more, so there is no key to keep unique and
     * nothing to deduplicate against: the same title always yields the same slug.
     */
    private String slug(String title) {
        String b =
                title == null
                        ? "event"
                        : title.toLowerCase(Locale.ROOT)
                                .replaceAll("[^a-z0-9\\s-]", "")
                                .replaceAll("\\s+", "-")
                                .replaceAll("-+", "-")
                                .replaceAll("^-|-$", "");
        return b.isBlank() ? "event" : b;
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
}
