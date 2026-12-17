package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.client.TicketCatalogPort;
import com.prestigeplanner.event.client.TicketCatalogSnapshot;
import com.prestigeplanner.event.dto.response.EventResponse;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.entity.EventStatus;
import com.prestigeplanner.event.kafka.event.EventApprovedEvent;
import com.prestigeplanner.event.kafka.event.EventCancelledEvent;
import com.prestigeplanner.event.kafka.event.EventPublishedEvent;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.service.AdminEventService;
import com.prestigeplanner.event.support.EventOutboxWriter;
import com.prestigeplanner.event.support.EventResponseMapper;

import static com.prestigeplanner.event.support.EventExceptions.conflict;
import static com.prestigeplanner.event.support.EventExceptions.notFound;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Owns the admin slice: the four approval-state transitions, against {@link EventRepository}, which
 * returns {@link Event}. The old path went through {@code EventRepositoryCustomImpl}, where a row
 * was flattened into {@code Map<String, Object>} by {@code eventMap} and every field the guards read
 * was hand-extracted back out - {@code is_pending_approval} and {@code is_approved} travelled as
 * {@code Object} and were coerced on arrival, so a renamed key read as {@code false} rather than
 * failing, and the guard that decides whether an event may be approved would simply answer "no".
 *
 * <p>The old repository call also hid which column changed: {@code adminState(id, "SUSPEND")} was a
 * stringly-typed dispatch over the typed {@code updateState}, and both reject and suspend passed
 * {@code "SUSPEND"} - a value nothing matched, so both fell through to the cancel branch. The two
 * call sites are now the {@code updateState} call they were always meant to be.
 *
 * <p>Two behaviours are deliberately preserved as-is:
 * <ul>
 *   <li>{@code suspend} asks nothing about approval state and accepts any event, but returns
 *       silently when the event is already cancelled.
 *   <li>Approving an event that is flagged approved but still pending is silence, not a conflict -
 *       no state change, no event, no error.
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class AdminEventServiceImpl implements AdminEventService {

    private static final String PENDING_APPROVE = "Only events pending approval can be approved";
    private static final String PENDING_REJECT = "Only events pending approval can be rejected";
    private static final String REJECT_REASON = "admin_reject";
    private static final String SUSPEND_REASON = "admin_suspend";

    /**
     * The admin listing maps each row with the shared {@link EventResponseMapper}, so the read
     * carries over from {@code EventApplicationService} without a mapper of its own.
     */
    private final EventRepository events;

    private final EventResponseMapper mapper;

    private final EventOutboxWriter outbox;

    private final TicketCatalogPort ticketCatalog;

    @Override
    public List<EventResponse> findAll(String status) {
        // Sweeps the elapsed events first, so the listing shows them already completed rather than
        // reporting the status the lifecycle job has not reached yet.
        events.completeElapsedEvents(Instant.now());
        // Admin sees everything a visitor must not: drafts that nobody asked to approve, plus
        // every non-draft state.
        return events.adminEvents(status).stream().map(mapper::response).toList();
    }

    @Override
    @Transactional
    public void approve(UUID id) {
        Event event = pending(id, PENDING_APPROVE);
        // Already approved is silence, not a conflict: no state change and no event.
        if (event.isApproved()) return;
        List<TicketCatalogSnapshot> catalogue = ticketCatalog.snapshots(id);
        outbox.write("EventApproved", id, new EventApprovedEvent(id, event.getOrganizerId(), event.getTitle()));
        if (!catalogue.isEmpty()) {
            // Events with configured ticket types go straight to PUBLISHED + active sales on approval.
            events.replaceTicketProjections(id, catalogue);
            events.updateState(id, "PUBLISHED", true, false, true);
            outbox.write("EventPublished", id, new EventPublishedEvent(id, event.getOrganizerId()));
            return;
        }
        // Fallback for legacy drafts with no ticket types: keep DRAFT until organizer adds tickets and publishes.
        events.updateState(id, null, true, false, null);
    }

    @Override
    @Transactional
    public void reject(UUID id) {
        cancel(pending(id, PENDING_REJECT), REJECT_REASON);
    }

    @Override
    @Transactional
    public void suspend(UUID id) {
        Event event = required(id);
        if (EventStatus.CANCELLED.equals(event.getStatus())) return;
        if (event.isPendingApproval()) {
            // A pending event is rejected rather than suspended; the reason is the only thing that
            // tells the two paths apart from outside.
            reject(id);
            return;
        }
        cancel(event, SUSPEND_REASON);
    }

    @Override
    @Transactional
    public void bulk(List<UUID> ids, boolean approve) {
        if (ids == null) return;
        // One transaction for the whole list: an id that fails takes the ids before it down too.
        ids.forEach(
                id -> {
                    if (approve) approve(id);
                    // suspend() already routes a pending event to reject and the rest to suspend, and
                    // reads the event through required() - so an unknown id answers 404 with the id,
                    // like every other path in this service.
                    else suspend(id);
                });
    }

    /**
     * Cancels the event under {@code reason} and announces it. The sales flag is closed explicitly
     * rather than left alone: CANCELLED is terminal, and passing {@code null} let the update
     * coalesce, so a cancelled event went on reporting its sales as active - which every reader of
     * {@code is_sales_active}, in this service and in order-service's registration guard, would
     * have to know not to trust.
     */
    private void cancel(Event event, String reason) {
        events.updateState(event.getId(), "CANCELLED", false, false, false);
        outbox.write(
                "EventCancelled",
                event.getId(),
                new EventCancelledEvent(event.getId(), event.getOrganizerId(), reason));
    }

    /** The event has to exist: an unknown id is a 404 carrying the id, not a 500. */
    private Event required(UUID id) {
        return events.findById(id).orElseThrow(() -> notFound(id));
    }

    /** ... and it has to be waiting for approval, or the call is a 409. */
    private Event pending(UUID id, String message) {
        Event event = required(id);
        if (!event.isPendingApproval()) throw conflict(message);
        return event;
    }
}
