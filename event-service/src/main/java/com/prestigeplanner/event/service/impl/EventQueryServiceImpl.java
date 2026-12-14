package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.dto.request.EventFilterRequest;
import com.prestigeplanner.event.dto.response.*;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.entity.EventStatus;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.service.EventQueryService;
import com.prestigeplanner.event.support.EventResponseMapper;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.*;

/**
 * The public read half of the event slice, against {@link EventRepository}, which returns
 * {@link Event}. It was the last facade: six one-line delegations to the god-class, and now the
 * queries themselves.
 *
 * <p>Two behaviours are preserved because tests pin them, and both are surprising:
 * <ul>
 *   <li>{@code page} MUTATES the filter it is handed - {@code publicEvents} forces
 *       {@code status=PUBLISHED} and {@code endDateFrom=now} on the caller's own object. A caller
 *       that reuses its request after the call sees it changed.
 *   <li>{@code page} slices in memory: every page reads the whole published set, and {@code page}/
 *       {@code size} are clamped rather than rejected - so a negative page is page 0, not a 400.
 * </ul>
 *
 * <p>{@code detail} and the two child listings refuse anything that is not published, and they all
 * refuse it the same way: an id that is unknown and an id whose event is not published are the same
 * answer, "Published event not found with id: ". The event's public URL carries that id, so no read
 * path needs the slug - which is why it is free to be a label rather than a key.
 */
@Service
@RequiredArgsConstructor
public class EventQueryServiceImpl implements EventQueryService {

    private final EventRepository events;
    private final EventResponseMapper mapper;

    @Override
    public EventPageResponse page(EventFilterRequest filter, int page, int size) {
        List<EventSummaryResponse> all = publicEvents(filter);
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

    @Override
    public List<String> cities() {
        return events.findActivePublishedCities(Instant.now());
    }

    @Override
    public List<EventSummaryResponse> featured() {
        EventFilterRequest f = new EventFilterRequest();
        f.setStatus("PUBLISHED");
        f.setIsFeatured(true);
        List<EventSummaryResponse> list = publicEvents(f).stream().limit(2).toList();
        if (list.isEmpty()) {
            EventFilterRequest fallback = new EventFilterRequest();
            fallback.setStatus("PUBLISHED");
            list = publicEvents(fallback).stream().limit(6).toList();
        }
        return list;
    }

    @Override
    public List<EventSummaryResponse> upcoming() {
        EventFilterRequest f = new EventFilterRequest();
        f.setStatus("PUBLISHED");
        return events.events(null, null, f).stream()
                .sorted(Comparator.comparing(Event::getStartDate))
                .limit(10)
                .map(mapper::summary)
                .toList();
    }

    @Override
    public EventDetailResponse detail(UUID id) {
        return mapper.detail(
                viewableById(id)
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.NOT_FOUND,
                                                "Published event not found with id: " + id)));
    }

    @Override
    public List<ScheduleResponse> schedules(UUID id) {
        ensurePublicEvent(id);
        return events.schedules(id).stream().map(mapper::schedule).toList();
    }

    @Override
    public List<TimelineResponse> timelines(UUID id) {
        ensurePublicEvent(id);
        return events.timelines(id).stream().map(mapper::timeline).toList();
    }

    private List<EventSummaryResponse> publicEvents(EventFilterRequest f) {
        if (f == null) f = new EventFilterRequest();
        f.setStatus("PUBLISHED");
        f.setEndDateFrom(Instant.now());
        var stream = events.events(null, null, f).stream().map(mapper::summary);
        String sort = f.getSort() == null ? "" : f.getSort().trim().toLowerCase(Locale.ROOT);
        if (sort.equals("soonest")) {
            stream = stream.sorted(Comparator.comparing(EventSummaryResponse::getStartDate,
                    Comparator.nullsLast(Comparator.naturalOrder())));
        } else if (sort.equals("most_attended")) {
            stream = stream.sorted(Comparator.comparing(EventSummaryResponse::getCurrentAttendees,
                    Comparator.nullsLast(Comparator.reverseOrder())));
        }
        return stream.toList();
    }

    /**
     * The single-Event reads also serve a COMPLETED Event read-only, so an attendee's order can
     * still open the Event it was for (decision 2026-11-26). Listings stay PUBLISHED-only, booking
     * is refused by order-service's own PUBLISHED guard, and {@code publicById} - which the AI
     * access check uses - is left unchanged.
     */
    private Optional<Event> viewableById(UUID id) {
        return events.byId(id).filter(e -> e.getStatus() == EventStatus.PUBLISHED
                || e.getStatus() == EventStatus.COMPLETED);
    }

    private void ensurePublicEvent(UUID id) {
        if (viewableById(id).isEmpty())
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "Published event not found with id: " + id);
    }
}
