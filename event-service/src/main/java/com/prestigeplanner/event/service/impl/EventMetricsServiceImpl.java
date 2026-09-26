package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.dto.response.EventMetricResponse;
import com.prestigeplanner.event.entity.EventOwnedMetrics;
import com.prestigeplanner.event.repository.EventMetricsRepository;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.service.EventMetricsService;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class EventMetricsServiceImpl implements EventMetricsService {
    private final EventMetricsRepository metrics;
    private final EventRepository events;

    @Override
    public EventMetricResponse find(UUID eventId, UUID owner) {
        ensureOwner(eventId, owner);
        return response(eventId, stored(eventId));
    }

    @Override
    public void increment(UUID eventId, String column) {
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

    /**
     * Reading is a write: the counters have no defaults to fall back on, so the row is created on
     * the way in. That is why a refused read has to fail in {@code ensureOwner}, before this runs -
     * a GET on someone else's event must not leave a metrics row behind.
     */
    private EventOwnedMetrics stored(UUID eventId) {
        metrics.ensure(eventId);
        return metrics.findById(eventId).orElseThrow();
    }

    private static EventMetricResponse response(UUID eventId, EventOwnedMetrics metric) {
        EventMetricResponse response = new EventMetricResponse();
        response.setEventId(eventId);
        response.setPageViews(metric.getPageViews());
        response.setTicketClicks(metric.getTicketClicks());
        response.setCheckoutCount(metric.getCheckoutCount());
        response.setCompletedCount(metric.getCompletedCount());
        response.setCheckedInCount(metric.getCheckedInCount());
        return response;
    }

    /**
     * Duplicated from {@code EventApplicationService.ensureOwner} on purpose: that one reads
     * through the Map-based repository layer, this one goes straight to the typed
     * {@link EventRepository}. Both answer the same 404, which is what the characterization test
     * pins - the event's existence stays hidden from a stranger either way.
     */
    private void ensureOwner(UUID eventId, UUID owner) {
        if (events.findByIdAndOrganizerId(eventId, owner).isEmpty())
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "Event not found with id: " + eventId);
    }
}
