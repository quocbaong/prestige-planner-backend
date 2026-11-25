package com.prestigeplanner.order.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.prestigeplanner.order.config.AiReadGrantFilter;
import com.prestigeplanner.order.dto.response.RegistrationDetailResponse;
import com.prestigeplanner.order.repository.RegistrationItemRepository;
import com.prestigeplanner.order.repository.RegistrationRepository;
import com.prestigeplanner.order.service.RegistrationService;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/internal/ai-read/orders")
@ConditionalOnProperty(name = "prestigeplanner.order.persistence-enabled", havingValue = "true")
public class AiReadOrderController {
    // All platform amounts are settled in VND.
    private static final String PLATFORM_CURRENCY = "VND";
    private final RegistrationService service;
    private final RegistrationRepository registrations;
    private final RegistrationItemRepository items;

    public AiReadOrderController(RegistrationService service, RegistrationRepository registrations, RegistrationItemRepository items) {
        this.service = service; this.registrations = registrations; this.items = items;
    }
    private static ResponseStatusException bad() { return new ResponseStatusException(HttpStatus.BAD_REQUEST); }
    private static UUID uuid(String value) { try { return UUID.fromString(value); } catch (Exception e) { throw bad(); } }
    private static void fields(JsonNode body, Set<String> allowed) {
        if (body == null || !body.isObject()) throw bad();
        body.fieldNames().forEachRemaining(key -> { if (!allowed.contains(key)) throw bad(); });
    }
    private static UUID subject(HttpServletRequest request) { return uuid((String) request.getAttribute(AiReadGrantFilter.SUBJECT)); }

    @PostMapping("/search")
    public Map<String, Object> search(@RequestBody JsonNode body, HttpServletRequest request) {
        fields(body, Set.of("timeframe", "limit", "cursor"));
        UUID owner = subject(request);
        String timeframe = body.has("timeframe") && body.get("timeframe").isTextual() ? body.get("timeframe").textValue() : "ALL";
        if ((body.has("timeframe") && !body.get("timeframe").isTextual()) || !Set.of("ALL", "UPCOMING", "PAST").contains(timeframe)) throw bad();
        int limit = 10;
        if (body.has("limit")) {
            if (!body.get("limit").isIntegralNumber() || !body.get("limit").canConvertToInt()) throw bad();
            limit = body.get("limit").intValue();
        }
        if (limit < 1 || limit > 10) throw bad();
        String binding = owner + ":" + timeframe + ":";
        int offset = 0;
        if (body.hasNonNull("cursor")) {
            if (!body.get("cursor").isTextual()) throw bad();
            try {
                String decoded = new String(Base64.getUrlDecoder().decode(body.get("cursor").textValue()), StandardCharsets.UTF_8);
                if (!decoded.startsWith(binding)) throw bad();
                offset = Integer.parseInt(decoded.substring(binding.length()));
                if (offset < 0) throw bad();
            } catch (IllegalArgumentException e) { throw bad(); }
        }
        Instant now = Instant.now();
        var ordered = service.mine(owner).stream().filter(r -> r.getEventStartDate() != null)
                .filter(r -> timeframe.equals("ALL") || (timeframe.equals("UPCOMING") == !r.getEventStartDate().isBefore(now)))
                .sorted(Comparator.comparing(RegistrationDetailResponse::getEventStartDate).thenComparing(RegistrationDetailResponse::getId)).toList();
        int from = Math.min(offset, ordered.size());
        int to = (int) Math.min((long) from + limit, ordered.size());
        boolean more = to < ordered.size();
        String next = more ? Base64.getUrlEncoder().withoutPadding().encodeToString((binding + to).getBytes(StandardCharsets.UTF_8)) : null;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", ordered.subList(from, to).stream().map(this::projection).toList());
        result.put("hasMore", more); result.put("nextCursor", next); result.put("asOf", now);
        return result;
    }

    @PostMapping("/{id}")
    public Map<String, Object> detail(@PathVariable UUID id, HttpServletRequest request) {
        UUID owner = subject(request);
        if (registrations.findById(id).filter(r -> owner.equals(r.getAttendeeId())).isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not found");
        return projection(service.mineDetail(id, owner));
    }

    @PostMapping("/ownership-checks")
    public Map<String, Object> ownership(@RequestBody JsonNode body) {
        fields(body, Set.of("subjectId", "ids"));
        if (!body.hasNonNull("subjectId") || !body.get("subjectId").isTextual() || !body.has("ids") || !body.get("ids").isArray() || body.get("ids").isEmpty() || body.get("ids").size() > 50) throw bad();
        UUID owner = uuid(body.get("subjectId").textValue());
        List<Map<String, Object>> results = new ArrayList<>();
        for (JsonNode node : body.get("ids")) {
            if (!node.isTextual()) throw bad();
            UUID id = uuid(node.textValue());
            results.add(Map.of("id", id, "owned", registrations.findById(id).map(r -> owner.equals(r.getAttendeeId())).orElse(false)));
        }
        return Map.of("results", results);
    }

    private Map<String, Object> projection(RegistrationDetailResponse r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", r.getId()); out.put("orderNumber", r.getOrderNumber() == null ? r.getId().toString() : r.getOrderNumber());
        out.put("eventId", r.getEventId()); out.put("eventTitle", r.getEventTitle()); out.put("status", r.getStatus());
        out.put("createdAt", r.getCreatedAt()); out.put("confirmedAt", r.getConfirmedAt()); out.put("cancelledAt", r.getCancelledAt());
        out.put("finalAmount", r.getFinalAmount() == null ? null : r.getFinalAmount().toPlainString()); out.put("currency", PLATFORM_CURRENCY);
        out.put("quantity", items.findByRegistrationIdOrderByTicketTypeIdAsc(r.getId()).stream().mapToInt(i -> i.getQuantity()).sum());
        out.put("tickets", r.getTickets() == null ? List.of() : r.getTickets().stream().map(t -> {
            Map<String, Object> ticket = new LinkedHashMap<>(); ticket.put("id", t.getId()); ticket.put("eventId", r.getEventId());
            ticket.put("registrationId", r.getId()); ticket.put("ticketTypeName", t.getTicketTypeName()); ticket.put("status", t.getStatus()); ticket.put("checkedInAt", t.getCheckedInAt()); return ticket;
        }).toList());
        return out;
    }
}
