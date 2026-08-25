package com.prestigeplanner.event.controller;

import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.dto.response.*;
import com.prestigeplanner.event.repository.EventRepository;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

@RestController
@RequestMapping("/api/v1/internal/events")
public class EventInternalController {
    private final EventRepository repository;
    private final byte[] expectedToken;

    EventInternalController(
            EventRepository repository,
            @Value("${prestigeplanner.event.compatibility-token}") String expectedToken) {
        this.repository = repository;
        this.expectedToken = expectedToken.getBytes(StandardCharsets.UTF_8);
    }

    @GetMapping("/{eventId}/ownership")
    EventOwnershipResponse ownership(
            @PathVariable UUID eventId, @RequestHeader("X-Service-Token") String token) {
        if (token == null
                || !MessageDigest.isEqual(expectedToken, token.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Invalid service credential");
        }
        Map<String, Object> e =
                repository
                        .byId(eventId)
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.NOT_FOUND,
                                                "Event not found with id: " + eventId));
        EventOwnershipResponse x = new EventOwnershipResponse();
        x.setEventId(eventId);
        x.setOrganizerId((UUID) e.get("organizer_id"));
        x.setTitle(text(e, "title"));
        x.setSlug(text(e, "slug"));
        x.setDescription(text(e, "description"));
        x.setShortDesc(text(e, "short_desc"));
        x.setCategory(text(e, "category"));
        x.setStatus(text(e, "status"));
        x.setVenue(text(e, "venue"));
        x.setAddress(text(e, "address"));
        x.setCity(text(e, "city"));
        x.setTimezone(text(e, "timezone"));
        x.setLatitude(number(e, "latitude"));
        x.setLongitude(number(e, "longitude"));
        x.setStartDate(instant(e, "start_date"));
        x.setEndDate(instant(e, "end_date"));
        x.setRegistrationDeadline(instant(e, "registration_deadline"));
        x.setPublishedAt(instant(e, "published_at"));
        x.setMaxAttendees(integer(e, "max_attendees"));
        x.setCurrentAttendees(integer(e, "current_attendees"));
        x.setIsApproved(bool(e, "is_approved"));
        x.setIsPendingApproval(bool(e, "is_pending_approval"));
        x.setIsSalesActive(bool(e, "is_sales_active"));
        x.setIsFeatured(bool(e, "is_featured"));
        x.setTags(tags(e.get("tags")));
        return x;
    }

    private static String text(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null ? null : String.valueOf(v);
    }

    private static Boolean bool(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v instanceof Boolean b ? b : Boolean.valueOf(String.valueOf(v));
    }

    private static Integer integer(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v instanceof Number n ? n.intValue() : null;
    }

    private static Double number(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v instanceof Number n ? n.doubleValue() : null;
    }

    private static Instant instant(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v instanceof Timestamp t ? t.toInstant() : v instanceof Instant i ? i : null;
    }

    private static List<String> tags(Object v) {
        if (v instanceof String[] a) return Arrays.asList(a);
        if (v instanceof java.sql.Array a)
            try {
                return Arrays.asList((String[]) a.getArray());
            } catch (Exception ignored) {
            }
        return List.of();
    }
}
