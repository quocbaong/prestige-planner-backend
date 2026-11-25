package com.prestigeplanner.event.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.entity.EventStatus;
import com.prestigeplanner.event.repository.EventRepository;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/internal/ai-read/events")
public class EventAiReadController {
    private final EventRepository events;
    public EventAiReadController(EventRepository events) { this.events = events; }
    @ExceptionHandler(ResponseStatusException.class)
    public org.springframework.http.ResponseEntity<Map<String, String>> failure(ResponseStatusException error) {
        if (error.getStatusCode().value() == 404)
            return org.springframework.http.ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("code", "EVENT_NOT_FOUND", "message", "Not found"));
        return org.springframework.http.ResponseEntity.status(error.getStatusCode()).body(Map.of("code", "EVENT_INVALID_REQUEST", "message", "Invalid request"));
    }
    private static ResponseStatusException bad() { return new ResponseStatusException(HttpStatus.BAD_REQUEST); }
    private static String text(JsonNode body, String name) {
        if (!body.hasNonNull(name)) return null;
        if (!body.get(name).isTextual()) throw bad();
        return body.get(name).textValue();
    }
    @PostMapping("/search")
    public Map<String, Object> search(@RequestBody JsonNode body) {
        if (body == null || !body.isObject()) throw bad();
        body.fieldNames().forEachRemaining(k -> { if (!Set.of("query", "city", "category", "fromDate", "limit", "cursor").contains(k)) throw bad(); });
        String query = text(body, "query"), city = text(body, "city"), category = text(body, "category"), date = text(body, "fromDate");
        Instant from = null;
        try { if (date != null) from = java.time.LocalDate.parse(date).atStartOfDay(java.time.ZoneOffset.UTC).toInstant(); } catch (Exception e) { throw bad(); }
        int limit = 10;
        if (body.has("limit")) {
            if (!body.get("limit").isIntegralNumber() || !body.get("limit").canConvertToInt()) throw bad();
            limit = body.get("limit").intValue();
        }
        if (limit < 1 || limit > 10) throw bad();
        int offset = 0;
        String cursor = text(body, "cursor");
        if (cursor != null) try {
            offset = Integer.parseInt(new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8));
            if (offset < 0) throw bad();
        } catch (IllegalArgumentException e) { throw bad(); }
        var found = events.searchEvents(null, query == null || query.isBlank() ? null : query, category, "PUBLISHED", city, from, null, null, null)
                .stream().filter(e -> e.getStatus() == EventStatus.PUBLISHED && e.isApproved()).toList();
        int start = Math.min(offset, found.size()), end = (int)Math.min((long)start + limit, found.size());
        boolean more = end < found.size();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", found.subList(start, end).stream().map(this::projection).toList());
        result.put("hasMore", more);
        result.put("nextCursor", more ? Base64.getUrlEncoder().withoutPadding().encodeToString(Integer.toString(end).getBytes(StandardCharsets.UTF_8)) : null);
        result.put("asOf", Instant.now());
        return result;
    }
    @PostMapping("/{id}")
    public Map<String, Object> detail(@PathVariable UUID id) {
        Event event = events.publicById(id).filter(e -> e.getStatus() == EventStatus.PUBLISHED && e.isApproved())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Not found"));
        return projection(event);
    }
    private Map<String, Object> projection(Event event) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", event.getId()); out.put("title", event.getTitle()); out.put("category", event.getCategory());
        out.put("description", event.getDescription());
        out.put("schedule", events.schedules(event.getId()).stream().map(s -> {
            Map<String, Object> item = new LinkedHashMap<>(); item.put("title", s.getTitle()); item.put("startAt", s.getStartTime()); item.put("endAt", s.getEndTime()); return item;
        }).toList());
        out.put("city", event.getCity()); out.put("venue", event.getVenue()); out.put("startAt", event.getStartDate());
        out.put("endAt", event.getEndDate()); out.put("timezone", event.getTimezone()); out.put("status", event.getStatus());
        return out;
    }
}
