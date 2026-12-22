package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.client.TicketCatalogPort;
import com.prestigeplanner.event.client.TicketCatalogSnapshot;
import com.prestigeplanner.event.dto.request.CreateEventRequest;
import com.prestigeplanner.event.dto.request.OnlineConfigRequest;
import com.prestigeplanner.event.dto.request.UpdateEventRequest;
import com.prestigeplanner.event.dto.response.EventResponse;
import com.prestigeplanner.event.dto.response.EventSummaryResponse;
import com.prestigeplanner.event.dto.response.OnlineConfigResponse;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.entity.EventOnlineConfig;
import com.prestigeplanner.event.kafka.event.EventApprovalRequestedEvent;
import com.prestigeplanner.event.kafka.event.EventCreatedEvent;
import com.prestigeplanner.event.kafka.event.EventPublishedEvent;
import com.prestigeplanner.event.repository.EventOnlineConfigRepository;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.service.EventManagementService;
import com.prestigeplanner.event.support.EventOutboxWriter;
import com.prestigeplanner.event.support.EventResponseMapper;
import com.prestigeplanner.event.support.EventVersionConflictAdvice;
import com.prestigeplanner.event.support.IdempotencyGuard;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static com.prestigeplanner.event.support.EventExceptions.bad;
import static com.prestigeplanner.event.support.EventExceptions.conflict;
import static com.prestigeplanner.event.support.EventExceptions.notFound;
import static com.prestigeplanner.event.support.EventExceptions.validateDates;
import static com.prestigeplanner.event.support.EventExceptions.validateRegistrationDeadline;
import static com.prestigeplanner.event.support.EventExceptions.validatePayload;
import static com.prestigeplanner.event.support.EventExceptions.validateRequired;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
 * <p>What a request may carry is stated in two places, and the split is deliberate: bean validation
 * runs on the DTO at the web layer, and {@code EventExceptions.validateRequired} plus
 * {@code validatePayload} run here for what no annotation expresses - the {@code category} enum label
 * behind a free-form String, and the width of each column. The paths that never reach the web layer
 * (a direct service call, and the update route, whose request DTO carries no constraints at all)
 * would otherwise be refused by the database, which comes back as a
 * {@code DataIntegrityViolationException}: a 5xx where the same payload over HTTP gets a 400. An
 * insert asks for the fields the row cannot be written without as well; an update does not, because
 * an absent field there means "leave the stored value alone".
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
    private final EventOnlineConfigRepository onlineConfigs;
    private final IdempotencyGuard idempotency;

    @Override
    public IdempotencyGuard.Result<EventResponse> create(UUID owner, CreateEventRequest r, String key) {
        return idempotency.create(owner, "event.create", key, r,
                () -> create(owner, r), EventResponse::getId, id -> findOwned(id, owner));
    }
    @Override
    @Transactional
    public EventResponse create(UUID owner, CreateEventRequest r) {
        if ((r.getShortDesc() == null || r.getShortDesc().isBlank()) && r.getDescription() != null && !r.getDescription().isBlank()) {
            String desc = r.getDescription().trim();
            r.setShortDesc(desc.length() <= 150 ? desc : desc.substring(0, 150));
        }
        // The parts of the payload the database would refuse, refused here instead - see
        // EventExceptions.validateRequired and validatePayload. Both run before the slug so a
        // rejected request writes nothing.
        validateRequired(r);
        validatePayload(r);
        if (com.prestigeplanner.event.support.EventExceptions.isOnlinePayload(r)
                && r.getSeatMap() != null && !r.getSeatMap().isNull()) {
            throw bad("Online events cannot have a seat map");
        }
        validateDates(r.getStartDate(), r.getEndDate());
        validateRegistrationDeadline(r.getStartDate(), r.getRegistrationDeadline());
        String slug = slug(r.getTitle());
        UUID id = events.insertEvent(owner, r, slug);
        if (r.getVenueId() != null || (r.getSeatMap() != null && !r.getSeatMap().isNull())) {
            Event created = events.byId(id).orElseThrow();
            if (r.getVenueId() != null) created.setVenueId(r.getVenueId());
            if (r.getSeatMap() != null && !r.getSeatMap().isNull()) created.setSeatMapJson(r.getSeatMap());
            events.save(created);
        }
        if (r.getOnlineConfig() != null && r.getOnlineConfig().getMeetingUrl() != null && !r.getOnlineConfig().getMeetingUrl().isBlank()) {
            saveOnlineConfig(id, r.getOnlineConfig());
        }
        outbox.write("EventCreated", id, new EventCreatedEvent(id, owner));
        return organizerResponse(events.byId(id).orElseThrow());
    }

    @Override
    @Transactional
    public EventResponse update(UUID id, UUID owner, UpdateEventRequest r) {
        if ((r.getShortDesc() == null || r.getShortDesc().isBlank()) && r.getDescription() != null && !r.getDescription().isBlank()) {
            String desc = r.getDescription().trim();
            r.setShortDesc(desc.length() <= 150 ? desc : desc.substring(0, 150));
        }
        // Same contract as create, and the same hole: UpdateEventRequest carries no constraint of its
        // own, so the @Valid the controller now states has nothing to enforce, and nothing stood
        // between the request and the database's cast of :category. An absent field is left alone, as
        // it is below.
        validatePayload(r);
        // The stored pair is the other half of the merge, so the check runs on what the row will
        // actually hold - not only on what the request carried.
        Event current = owned(id, owner);
        Long expectedVersion = r.getExpectedVersion();
        if (expectedVersion != null && current.getVersion() != expectedVersion) {
            throw new EventVersionConflictAdvice.Conflict();
        }
        Instant start = r.getStartDate() == null ? current.getStartDate() : r.getStartDate();
        Instant end = r.getEndDate() == null ? current.getEndDate() : r.getEndDate();
        validateDates(start, end);
        Instant registrationDeadline = r.getRegistrationDeadline() == null
                ? current.getRegistrationDeadline() : r.getRegistrationDeadline();
        validateRegistrationDeadline(start, registrationDeadline);
        // A title was given, so the slug is recomputed from it - and because the derivation is pure,
        // re-saving the title the event already has lands on the slug it already has. Null is the
        // only value that leaves the slug alone.
        String slug = r.getTitle() == null ? null : slug(r.getTitle());
        int updated = events.updateEvent(id, r, slug);
        if (updated == 0 && expectedVersion != null) {
            throw new EventVersionConflictAdvice.Conflict();
        }
        if (r.getVenueId() != null || r.getSeatMap() != null) {
            Event entity = owned(id, owner);
            boolean isOnline = "ONLINE".equalsIgnoreCase(entity.getEventFormat());
            if (isOnline && r.getSeatMap() != null && !r.getSeatMap().isNull()) {
                throw bad("Online events cannot have a seat map");
            }
            if (r.getVenueId() != null) entity.setVenueId(r.getVenueId());
            if (r.getSeatMap() != null) entity.setSeatMapJson(r.getSeatMap().isNull() ? null : r.getSeatMap());
            events.save(entity);
        }
        if (r.getOnlineConfig() != null) {
            saveOnlineConfig(id, r.getOnlineConfig());
        }
        return organizerResponse(owned(id, owner));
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
        // Approval reviews what attendees will see; without a cover image the public pages would
        // have nothing real to show. Drafts may still be saved without one.
        if (isBlank(e.getThumbnailUrl()) && isBlank(e.getBannerUrl()))
            throw conflict("Event has no cover image. Add an image before submitting for approval.");
        // Asks for approval; it does not grant it, so the status stays DRAFT.
        events.state(id, null, null, true, null);
        outbox.write("EventApprovalRequested", id, new EventApprovalRequestedEvent(id, owner));
        return organizerResponse(events.byId(id).orElseThrow());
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
        return organizerResponse(events.byId(id).orElseThrow());
    }

    @Override
    @Transactional
    public EventResponse toggleSales(UUID id, UUID owner) {
        Event e = owned(id, owner);
        if (!"PUBLISHED".equals(status(e)))
            throw bad("Only published events can pause/resume sales.");
        events.state(id, null, null, null, !e.isSalesActive());
        return organizerResponse(events.byId(id).orElseThrow());
    }

    @Override
    public List<EventSummaryResponse> findByOwner(UUID owner) {
        // Ordering is the repository's: created_at desc.
        return events.events(owner.toString(), null, null).stream().map(mapper::summary).toList();
    }

    @Override
    public EventResponse findOwned(UUID id, UUID owner) {
        return organizerResponse(owned(id, owner));
    }

    private EventResponse organizerResponse(Event event) {
        EventResponse response = mapper.response(event);
        response.setVersion(event.getVersion());
        return response;
    }

    /** The owner scope: an event that exists but belongs to someone else reads as missing. */
    private Event owned(UUID id, UUID owner) {
        return events.byOwner(id, owner).orElseThrow(() -> notFound(id));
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


    @Override
    @Transactional(readOnly = true)
    public OnlineConfigResponse getOnlineConfig(UUID eventId, UUID owner) {
        Event event = owned(eventId, owner);
        return onlineConfigs.findByEventId(eventId)
                .map(cfg -> {
                    int mins = cfg.getOpensMinutesBefore() != null ? cfg.getOpensMinutesBefore() : 30;
                    return OnlineConfigResponse.builder()
                            .platform(cfg.getPlatform())
                            .meetingUrl(cfg.getMeetingUrl())
                            .meetingId(cfg.getMeetingId())
                            .passcode(cfg.getPasscode())
                            .accessInstructions(cfg.getAccessInstructions())
                            .opensMinutesBefore(mins)
                            .opensAt(event.getStartDate() != null ? event.getStartDate().minusSeconds(mins * 60L) : null)
                            .build();
                })
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy cấu hình trực tuyến cho sự kiện này"));
    }

    @Override
    @Transactional
    public OnlineConfigResponse updateOnlineConfig(UUID eventId, UUID owner, OnlineConfigRequest request) {
        Event event = owned(eventId, owner);
        saveOnlineConfig(eventId, request);
        return getOnlineConfig(eventId, owner);
    }

    private void saveOnlineConfig(UUID eventId, OnlineConfigRequest cfg) {
        if (cfg == null || cfg.getMeetingUrl() == null || cfg.getMeetingUrl().isBlank()) {
            onlineConfigs.deleteByEventId(eventId);
            return;
        }
        EventOnlineConfig entity = onlineConfigs.findByEventId(eventId)
                .orElseGet(() -> EventOnlineConfig.builder().eventId(eventId).createdAt(Instant.now()).build());
        entity.setPlatform(cfg.getPlatform() != null && !cfg.getPlatform().isBlank() ? cfg.getPlatform() : "OTHER");
        entity.setMeetingUrl(cfg.getMeetingUrl().trim());
        entity.setMeetingId(cfg.getMeetingId() != null && !cfg.getMeetingId().isBlank() ? cfg.getMeetingId().trim() : null);
        entity.setPasscode(cfg.getPasscode() != null && !cfg.getPasscode().isBlank() ? cfg.getPasscode().trim() : null);
        entity.setAccessInstructions(cfg.getAccessInstructions() != null && !cfg.getAccessInstructions().isBlank() ? cfg.getAccessInstructions().trim() : null);
        entity.setOpensMinutesBefore(cfg.getOpensMinutesBefore() != null ? cfg.getOpensMinutesBefore() : 30);
        entity.setUpdatedAt(Instant.now());
        onlineConfigs.save(entity);
    }

    private static String status(Event e) {
        return e.getStatus() == null ? null : e.getStatus().name();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
