package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.dto.request.EventFilterRequest;
import com.prestigeplanner.event.dto.response.*;
import com.prestigeplanner.event.entity.Event;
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
 * <p>{@code detail} and the two child listings refuse anything that is not published, but they
 * refuse with different messages: an unknown slug is "Event not found with slug: ", while an
 * existing-but-unpublished event is "Published event not found with id: ". That asymmetry is
 * preserved as-is.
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
    public List<EventSummaryResponse> featured() {
        EventFilterRequest f = new EventFilterRequest();
        f.setStatus("PUBLISHED");
        f.setIsFeatured(true);
        return publicEvents(f).stream().limit(2).toList();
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
    public EventDetailResponse detail(String slug) {
        return mapper.detail(
                events.bySlug(slug)
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.NOT_FOUND,
                                                "Event not found with slug: " + slug)));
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
        return events.events(null, null, f).stream().map(mapper::summary).toList();
    }

    private void ensurePublicEvent(UUID id) {
        if (events.publicById(id).isEmpty())
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "Published event not found with id: " + id);
    }
}
