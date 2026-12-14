package com.prestigeplanner.event.support;

import com.prestigeplanner.event.dto.request.EventPayload;
import com.prestigeplanner.event.entity.EventCategory;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Shared {@link ResponseStatusException} factory and validation methods used across event services.
 */
public final class EventExceptions {

    public static final String DATES_REQUIRED = "Event must have valid start and end dates";
    public static final String DATES_ORDER = "Start date must be before end date";

    /** The labels {@code event_category} accepts, for the message {@link #validateCategory} throws. */
    private static final Set<String> CATEGORIES =
            Arrays.stream(EventCategory.values()).map(Enum::name).collect(Collectors.toUnmodifiableSet());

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

    /** A registration deadline may coincide with, but cannot follow, the event start. */
    public static void validateRegistrationDeadline(Instant start, Instant registrationDeadline) {
        if (registrationDeadline != null && registrationDeadline.isAfter(start)) {
            throw bad("Hạn đăng ký phải trước hoặc bằng thời gian bắt đầu sự kiện");
        }
    }

    /**
     * Validates that the fields the {@code events} row cannot be written without are present. Only an
     * insert asks this: an update writes each column through {@code coalesce}, so an absent field there
     * means "leave the stored value alone" rather than "missing".
     *
     * <p>These are the five columns declared {@code NOT NULL} in {@code V1__event_schema.sql} and the
     * five the DTO marks {@code @NotBlank}. Bean validation would state the same thing over HTTP, but
     * it runs on {@code @Valid} at the web layer and a direct service call skips it, so without this
     * the row was refused by the database and the caller saw a 5xx where the same payload over HTTP
     * gets a 400.
     */
    public static boolean isOnlinePayload(EventPayload payload) {
        if (payload == null) return false;
        String format = payload.getEventFormat();
        if (format != null && "ONLINE".equalsIgnoreCase(format.trim())) {
            return true;
        }
        if (payload.getOnlineConfig() != null) {
            return true;
        }
        List<String> tags = payload.getTags();
        return tags != null && tags.stream().anyMatch(t -> "ONLINE".equalsIgnoreCase(t) || "VIRTUAL".equalsIgnoreCase(t));
    }

    public static void validateRequired(EventPayload payload) {
        required("title", payload.getTitle());
        required("description", payload.getDescription());
        if (!isOnlinePayload(payload)) {
            required("venue", payload.getVenue());
            required("address", payload.getAddress());
            required("city", payload.getCity());
        }
    }

    /**
     * Holds a request to what the {@code events} row will actually accept, for the parts of it no
     * annotation on the DTO can express: the {@code category} is a free-form String on the request
     * and an enum column in the database, and nothing states the width of a column.
     *
     * <p>Bean validation cannot cover this, because it runs on {@code @Valid} at the web layer and a
     * direct service call skips it - so without this the row was refused by the database, which comes
     * back as a {@code DataIntegrityViolationException}: no handler catches that, so a payload the
     * caller can plainly see is wrong surfaced as a 500 rather than the 400 the same payload gets
     * over HTTP. The widths are the ones in {@code V1__event_schema.sql}; the remaining String
     * columns ({@code description}, {@code address}) are TEXT and have no ceiling to hold anyone to.
     *
     * <p>Null is skipped rather than refused: an update writes every column through {@code coalesce},
     * so an absent field means "leave the stored value alone".
     */
    public static void validatePayload(EventPayload payload) {
        maxLength("title", payload.getTitle(), 300);
        maxLength("shortDesc", payload.getShortDesc(), 500);
        maxLength("venue", payload.getVenue(), 300);
        maxLength("city", payload.getCity(), 100);
        maxLength("timezone", payload.getTimezone(), 64);
        maxLength("bannerUrl", payload.getBannerUrl(), 1000);
        maxLength("thumbnailUrl", payload.getThumbnailUrl(), 1000);
        validateCategory(payload.getCategory());
        validateEventFormat(payload.getEventFormat());
    }

    private static void validateEventFormat(String eventFormat) {
        if (eventFormat == null || eventFormat.isBlank()) return;
        String upper = eventFormat.trim().toUpperCase(Locale.ROOT);
        if (!"ONLINE".equals(upper) && !"OFFLINE".equals(upper)) {
            throw bad("Unknown eventFormat '" + eventFormat + "'. Expected ONLINE or OFFLINE");
        }
    }

    /**
     * The repository upper-cases the label before the cast ({@code EventRepositoryCustomImpl.category}),
     * so the guard reads it the same way - a lower-case label that names a real category is accepted,
     * and one that only looks like it after trimming is not.
     */
    private static void validateCategory(String category) {
        if (category == null || category.isBlank()) return;
        if (!CATEGORIES.contains(category.toUpperCase(Locale.ROOT))) {
            throw bad("Unknown event category '" + category + "'. Expected one of " + CATEGORIES);
        }
    }

    private static void maxLength(String field, String value, int max) {
        if (value != null && value.length() > max) {
            throw bad(field + " must be at most " + max + " characters");
        }
    }

    /** Blank counts as absent: the column is {@code NOT NULL} but it takes an empty string happily. */
    private static void required(String field, String value) {
        if (value == null || value.isBlank()) {
            throw bad(field + " is required");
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

    /** The shape every "no such row" answer takes: the resource that was asked for, then its id. */
    public static ResponseStatusException notFound(String resource, UUID id) {
        return new ResponseStatusException(
                HttpStatus.NOT_FOUND, resource + " not found with id: " + id);
    }

    public static ResponseStatusException notFound(UUID id) {
        return notFound("Event", id);
    }
}
