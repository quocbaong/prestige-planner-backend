package com.prestigeplanner.event.support;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.UUID;

/**
 * Shared {@link ResponseStatusException} factory and validation methods used across event services.
 */
public final class EventExceptions {

    public static final String DATES_REQUIRED = "Event must have valid start and end dates";
    public static final String DATES_ORDER = "Start date must be before end date";

    private EventExceptions() {}

    /**
     * Validates that both dates are present and that start is chronologically before end.
     */
    public static void validateDates(Instant start, Instant end) {
        if (start == null || end == null) {
            throw bad(DATES_REQUIRED);
        }
        if (!start.isBefore(end)) {
            throw bad(DATES_ORDER);
        }
    }

    public static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    public static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    public static ResponseStatusException notFound(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }

    public static ResponseStatusException notFound(UUID id) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Event not found with id: " + id);
    }
}
