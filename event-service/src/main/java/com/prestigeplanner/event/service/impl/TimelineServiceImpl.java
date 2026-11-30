package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.dto.request.TimelineRequest;
import com.prestigeplanner.event.dto.response.TimelineResponse;
import com.prestigeplanner.event.entity.EventTimeline;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.repository.TimelineRepository;
import com.prestigeplanner.event.service.TimelineService;
import com.prestigeplanner.event.support.IdempotencyGuard;

import static com.prestigeplanner.event.support.EventExceptions.bad;
import static com.prestigeplanner.event.support.EventExceptions.notFound;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Owns the owner-scoped half of the timeline slice, against {@link TimelineRepository}, which
 * returns {@link EventTimeline}. The old path went through {@code EventRepositoryCustomImpl}, where
 * each row arrived as a {@code Map<String, Object>} flattened by {@code timelineMap} and the one-row
 * lookups went through a table-name switch ({@code child("event_timelines", ...)}) that had to
 * accept every child table the god-class knew about.
 *
 * <p>That switch is what disappears here: {@code findByIdAndEventId} is the same query the
 * {@code "event_timelines"} branch ran, typed, with no table name to get wrong.
 *
 * <p>Two asymmetries between create and update are carried over deliberately, because the
 * characterization tests pin them:
 * <ul>
 *   <li>{@code create} substitutes defaults for a <em>blank</em> status or priority, not only for a
 *       null one - the column defaults would apply to SQL NULL, which never reaches here. The test
 *       pins {@code "   "} becoming {@code PENDING}.
 *   <li>{@code update} does not: a blank status is written through verbatim, so the same blank that
 *       becomes {@code PENDING} on insert is stored as {@code ""} on update.
 * </ul>
 *
 * <p>Nothing here validates {@code progress} against its 0-100 CHECK constraint, or {@code status}
 * against the column's 20 characters. The DTO carries {@code @Min}/{@code @Max} but those are
 * web-layer only, so a direct call reaches the database and comes back as a
 * {@code DataIntegrityViolationException}, not a 400. That was pinned before this move and is left
 * exactly as it was.
 *
 * <p>The public read path - {@code timelines(UUID)} on a PUBLISHED event - is deliberately NOT
 * here: it belongs to the event slice, whose existence check is {@code publicById}'s own predicate.
 * It stays on the god-class until that slice moves.
 */
@Service
@RequiredArgsConstructor
public class TimelineServiceImpl implements TimelineService {

    private static final String TITLE_REQUIRED = "Timeline title and dueDate are required";

    private final TimelineRepository timelines;
    private final EventRepository events;
    private final IdempotencyGuard idempotency;

    @Override
    public IdempotencyGuard.Result<TimelineResponse> create(UUID eventId, UUID owner, TimelineRequest r, String key) {
        ensureOwner(eventId, owner);
        // Timeline keys are actor-scoped. Include the parent so a replay must target the same URL.
        return idempotency.create(owner, "timeline.create", key, List.of(eventId, r),
                () -> create(eventId, owner, r), TimelineResponse::getId, id -> {
                    ensureOwner(eventId, owner);
                    return response(timelines.findByIdAndEventId(id, eventId)
                            .orElseThrow(() -> notFound("Timeline", id)));
                });
    }

    @Override
    public List<TimelineResponse> findOwned(UUID eventId, UUID owner) {
        ensureOwner(eventId, owner);
        return timelines.findByEventIdOrderBySortOrderAscDueDateAsc(eventId).stream()
                .map(TimelineServiceImpl::response)
                .toList();
    }

    @Override
    public TimelineResponse create(UUID eventId, UUID owner, TimelineRequest r) {
        // The owner check runs first, so a stranger asking about someone else's event is told the
        // event is missing rather than handed a validation error about a timeline they cannot see.
        ensureOwner(eventId, owner);
        if (blank(r.getTitle()) || r.getDueDate() == null) throw bad(TITLE_REQUIRED);

        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        timelines.save(EventTimeline.builder()
                .id(id)
                .eventId(eventId)
                .title(r.getTitle())
                .description(r.getDescription())
                .dueDate(r.getDueDate())
                .status(defaultText(r.getStatus(), "PENDING"))
                .assignee(r.getAssignee())
                .priority(defaultText(r.getPriority(), "NORMAL"))
                .progress(value(r.getProgress()))
                .sortOrder(value(r.getSortOrder()))
                .createdAt(now)
                .updatedAt(now)
                .build());

        // Read the row back rather than mapping the builder: the old path re-read through child(),
        // so the response has always reported stored state rather than intended state.
        return response(timelines.findByIdAndEventId(id, eventId).orElseThrow());
    }

    @Override
    public TimelineResponse update(UUID eventId, UUID id, UUID owner, TimelineRequest r) {
        ensureOwner(eventId, owner);
        EventTimeline timeline = timelines.findByIdAndEventId(id, eventId)
                .orElseThrow(() -> notFound("Timeline", id));

        // Null means "leave unchanged". No defaultText here - see the class note on the asymmetry.
        if (r.getTitle() != null) timeline.setTitle(r.getTitle());
        if (r.getDescription() != null) timeline.setDescription(r.getDescription());
        if (r.getDueDate() != null) timeline.setDueDate(r.getDueDate());
        if (r.getStatus() != null) timeline.setStatus(r.getStatus());
        if (r.getAssignee() != null) timeline.setAssignee(r.getAssignee());
        if (r.getPriority() != null) timeline.setPriority(r.getPriority());
        if (r.getProgress() != null) timeline.setProgress(r.getProgress());
        if (r.getSortOrder() != null) timeline.setSortOrder(r.getSortOrder());
        timeline.setUpdatedAt(Instant.now());
        timelines.save(timeline);

        return response(timelines.findByIdAndEventId(id, eventId).orElseThrow());
    }

    @Override
    public void delete(UUID eventId, UUID id, UUID owner) {
        ensureOwner(eventId, owner);
        // Scoped to the event as well as the id, so a timeline belonging to another event is
        // indistinguishable from one that never existed.
        timelines.delete(timelines.findByIdAndEventId(id, eventId)
                .orElseThrow(() -> notFound("Timeline", id)));
    }

    /** The owner scope: an event that exists but belongs to someone else reads as missing. */
    private void ensureOwner(UUID eventId, UUID owner) {
        if (events.findByIdAndOrganizerId(eventId, owner).isEmpty()) throw notFound(eventId);
    }

    private static TimelineResponse response(EventTimeline t) {
        TimelineResponse x = new TimelineResponse();
        x.setId(t.getId());
        x.setEventId(t.getEventId());
        x.setTitle(t.getTitle());
        x.setDescription(t.getDescription());
        x.setDueDate(t.getDueDate());
        x.setStatus(t.getStatus());
        x.setAssignee(t.getAssignee());
        x.setPriority(t.getPriority());
        x.setProgress(t.getProgress());
        x.setSortOrder(t.getSortOrder());
        x.setCreatedAt(t.getCreatedAt());
        x.setUpdatedAt(t.getUpdatedAt());
        return x;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    /** Blank counts as missing, not just null - the column defaults only cover SQL NULL. */
    private static String defaultText(String value, String fallback) {
        return blank(value) ? fallback : value;
    }

    private static int value(Integer value) {
        return value == null ? 0 : value;
    }
}
