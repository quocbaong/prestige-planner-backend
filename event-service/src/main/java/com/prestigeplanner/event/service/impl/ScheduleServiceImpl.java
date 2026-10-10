package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.dto.request.ScheduleRequest;
import com.prestigeplanner.event.dto.response.ScheduleResponse;
import com.prestigeplanner.event.entity.EventSchedule;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.repository.ScheduleRepository;
import com.prestigeplanner.event.service.ScheduleService;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Owns the owner-scoped half of the schedule slice, against {@link ScheduleRepository}, which
 * returns {@link EventSchedule}. The old path went through {@code EventRepositoryCustomImpl}: each
 * row was flattened into a {@code Map<String, Object>} by {@code scheduleMap}, the one-row lookups
 * went through a table-name switch ({@code child("event_schedules", ...)}), and the update path
 * pulled the stored start/end back out of that map with {@code instant(current, "start_time")} to
 * validate the merged dates. All three are gone: {@code findByIdAndEventId} is the same query the
 * {@code "event_schedules"} branch ran, typed.
 *
 * <p>The public read path - {@code schedules(UUID)} on a PUBLISHED event - is deliberately NOT here.
 * It belongs to the event slice, whose existence check is {@code publicById}'s own predicate, so it
 * stays on the god-class until that slice moves; that is also why {@code repo.schedules} and the
 * {@code scheduleMap} it uses still exist.
 *
 * <p>Two things are duplicated from the god-class on purpose, and both must be kept in step with it:
 * <ul>
 *   <li>{@code validateDates} - the event slice still calls its own private copy. The wording is
 *       pinned by the characterization tests, including the quirk that a <em>schedule</em> reports
 *       its date problem as an "Event" problem, because the helper is worded for the event slice.
 *   <li>{@code ensureOwner} - the same owner-scope check every owner-scoped slice performs.
 * </ul>
 *
 * <p>Nothing here checks the title against the column's 300 characters. The characterization test
 * pins that a 301-character title reaches the database and comes back as a
 * {@code DataIntegrityViolationException} - a 5xx, not a 400 - and that is left as it was.
 *
 * <p>The create/update asymmetry is also deliberate: only {@code create} rejects a blank title. The
 * column is NOT NULL rather than non-empty, so {@code update} writes an empty string through.
 */
@Service
@RequiredArgsConstructor
public class ScheduleServiceImpl implements ScheduleService {

    private static final String TITLE_REQUIRED = "Schedule title is required";
    private static final String DATES_REQUIRED = "Event must have valid start and end dates";
    private static final String DATES_ORDER = "Start date must be before end date";

    private final ScheduleRepository schedules;
    private final EventRepository events;

    @Override
    public List<ScheduleResponse> findOwned(UUID eventId, UUID owner) {
        ensureOwner(eventId, owner);
        return schedules.findByEventIdOrderBySortOrderAscStartTimeAsc(eventId).stream()
                .map(ScheduleServiceImpl::response)
                .toList();
    }

    @Override
    public ScheduleResponse create(UUID eventId, UUID owner, ScheduleRequest r) {
        // The owner check runs first, so a stranger asking about someone else's event is told the
        // event is missing rather than handed a validation error about a schedule they cannot see.
        ensureOwner(eventId, owner);
        // The title check runs before the dates, so a request wrong in both ways reports the title.
        if (blank(r.getTitle())) throw badRequest(TITLE_REQUIRED);
        validateDates(r.getStartTime(), r.getEndTime());

        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        schedules.save(EventSchedule.builder()
                .id(id)
                .eventId(eventId)
                .title(r.getTitle())
                .description(r.getDescription())
                .startTime(r.getStartTime())
                .endTime(r.getEndTime())
                .speaker(r.getSpeaker())
                .location(r.getLocation())
                .icon(r.getIcon())
                .sortOrder(value(r.getSortOrder()))
                .createdAt(now)
                .updatedAt(now)
                .build());

        // Read the row back rather than mapping the builder: the old path re-read through child(),
        // so the response has always reported stored state rather than intended state.
        return response(schedules.findByIdAndEventId(id, eventId).orElseThrow());
    }

    @Override
    public ScheduleResponse update(UUID eventId, UUID id, UUID owner, ScheduleRequest r) {
        ensureOwner(eventId, owner);
        EventSchedule schedule = schedules.findByIdAndEventId(id, eventId)
                .orElseThrow(() -> notFound("Schedule", id));

        // Validate the merged pair, so an edit that moves only one side past the other's stored
        // value is still refused.
        validateDates(
                r.getStartTime() == null ? schedule.getStartTime() : r.getStartTime(),
                r.getEndTime() == null ? schedule.getEndTime() : r.getEndTime());

        // Null means "leave unchanged". No blank-title check here - see the class note.
        if (r.getTitle() != null) schedule.setTitle(r.getTitle());
        if (r.getDescription() != null) schedule.setDescription(r.getDescription());
        if (r.getStartTime() != null) schedule.setStartTime(r.getStartTime());
        if (r.getEndTime() != null) schedule.setEndTime(r.getEndTime());
        if (r.getSpeaker() != null) schedule.setSpeaker(r.getSpeaker());
        if (r.getLocation() != null) schedule.setLocation(r.getLocation());
        if (r.getIcon() != null) schedule.setIcon(r.getIcon());
        if (r.getSortOrder() != null) schedule.setSortOrder(r.getSortOrder());
        schedule.setUpdatedAt(Instant.now());
        schedules.save(schedule);

        return response(schedules.findByIdAndEventId(id, eventId).orElseThrow());
    }

    @Override
    public void delete(UUID eventId, UUID id, UUID owner) {
        ensureOwner(eventId, owner);
        // Scoped to the event as well as the id, so a schedule belonging to another event is
        // indistinguishable from one that never existed.
        schedules.delete(schedules.findByIdAndEventId(id, eventId)
                .orElseThrow(() -> notFound("Schedule", id)));
    }

    /** The owner scope: an event that exists but belongs to someone else reads as missing. */
    private void ensureOwner(UUID eventId, UUID owner) {
        if (events.findByIdAndOrganizerId(eventId, owner).isEmpty())
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "Event not found with id: " + eventId);
    }

    /**
     * Worded for the event slice, which is where this rule started; a schedule reports its date
     * problem as an "Event" problem. Pinned by the characterization tests, so keep the wording.
     */
    private static void validateDates(Instant start, Instant end) {
        if (start == null || end == null) throw badRequest(DATES_REQUIRED);
        if (!start.isBefore(end)) throw badRequest(DATES_ORDER);
    }

    private static ScheduleResponse response(EventSchedule s) {
        ScheduleResponse x = new ScheduleResponse();
        x.setId(s.getId());
        x.setEventId(s.getEventId());
        x.setTitle(s.getTitle());
        x.setDescription(s.getDescription());
        x.setStartTime(s.getStartTime());
        x.setEndTime(s.getEndTime());
        x.setSpeaker(s.getSpeaker());
        x.setLocation(s.getLocation());
        x.setIcon(s.getIcon());
        x.setSortOrder(s.getSortOrder());
        x.setCreatedAt(s.getCreatedAt());
        x.setUpdatedAt(s.getUpdatedAt());
        return x;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static int value(Integer value) {
        return value == null ? 0 : value;
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException notFound(String resource, UUID id) {
        return new ResponseStatusException(
                HttpStatus.NOT_FOUND, resource + " not found with id: " + id);
    }
}
