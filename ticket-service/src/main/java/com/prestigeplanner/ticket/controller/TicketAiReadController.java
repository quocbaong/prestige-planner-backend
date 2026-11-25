package com.prestigeplanner.ticket.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.prestigeplanner.ticket.config.AiReadGrantFilter;
import com.prestigeplanner.ticket.entity.Ticket;
import com.prestigeplanner.ticket.entity.TicketType;
import com.prestigeplanner.ticket.repository.TicketRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/internal/ai-read/tickets")
@ConditionalOnProperty(name = "prestigeplanner.ticket.persistence-enabled", havingValue = "true")
public class TicketAiReadController {
    private final EntityManager em;
    private final TicketRepository tickets;
    public TicketAiReadController(EntityManager em, TicketRepository tickets) { this.em = em; this.tickets = tickets; }
    private ResponseStatusException bad() { return new ResponseStatusException(HttpStatus.BAD_REQUEST); }
    private UUID uuid(String value) { try { return UUID.fromString(value); } catch (Exception e) { throw bad(); } }
    private void fields(JsonNode body, Set<String> allowed) {
        if (body == null || !body.isObject()) throw bad();
        body.fieldNames().forEachRemaining(key -> { if (!allowed.contains(key)) throw bad(); });
    }
    private UUID optionalUuid(JsonNode body, String key) {
        if (!body.has(key)) return null;
        if (!body.get(key).isTextual()) throw bad();
        return uuid(body.get(key).textValue());
    }
    private UUID subject(HttpServletRequest request) { return uuid((String) request.getAttribute(AiReadGrantFilter.SUBJECT)); }
    @PostMapping("/search")
    @Transactional(readOnly = true)
    public Map<String, Object> search(@RequestBody JsonNode body, HttpServletRequest request) {
        fields(body, Set.of("eventId", "registrationId", "limit", "cursor"));
        UUID owner = subject(request), event = optionalUuid(body, "eventId"), registration = optionalUuid(body, "registrationId");
        int limit = 10;
        if (body.has("limit")) { if (!body.get("limit").isIntegralNumber() || !body.get("limit").canConvertToInt()) throw bad(); limit = body.get("limit").intValue(); }
        if (limit < 1 || limit > 10) throw bad();
        String binding = owner + ":" + event + ":" + registration;
        int offset = 0;
        if (body.hasNonNull("cursor")) {
            if (!body.get("cursor").isTextual()) throw bad();
            try {
                String decoded = new String(Base64.getUrlDecoder().decode(body.get("cursor").textValue()), StandardCharsets.UTF_8);
                if (!decoded.startsWith(binding + ":")) throw bad();
                offset = Integer.parseInt(decoded.substring(binding.length() + 1));
                if (offset < 0) throw bad();
            } catch (IllegalArgumentException e) { throw bad(); }
        }
        String jpql = "select t, tt from Ticket t, TicketType tt where t.ticketTypeId = tt.id and t.ownerId = :owner"
                + (event == null ? "" : " and t.eventId = :event")
                + (registration == null ? "" : " and t.registrationId = :registration") + " order by t.id";
        var query = em.createQuery(jpql, Object[].class);
        query.setParameter("owner", owner); if (event != null) query.setParameter("event", event); if (registration != null) query.setParameter("registration", registration);
        var rows = query.setFirstResult(offset).setMaxResults(limit + 1).getResultList();
        boolean more = rows.size() > limit;
        var items = rows.stream().limit(limit).map(row -> projection((Ticket) row[0], (TicketType) row[1])).toList();
        String next = more ? Base64.getUrlEncoder().withoutPadding().encodeToString((binding + ":" + (offset + limit)).getBytes(StandardCharsets.UTF_8)) : null;
        Map<String, Object> result = new LinkedHashMap<>(); result.put("items", items); result.put("hasMore", more); result.put("nextCursor", next); result.put("asOf", Instant.now()); return result;
    }
    @PostMapping("/{id}")
    @Transactional(readOnly = true)
    public Map<String, Object> detail(@PathVariable UUID id, HttpServletRequest request) {
        var rows = em.createQuery("select t, tt from Ticket t, TicketType tt where t.ticketTypeId = tt.id and t.id = :id and t.ownerId = :owner", Object[].class)
                .setParameter("id", id).setParameter("owner", subject(request)).getResultList();
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not found");
        return projection((Ticket) rows.get(0)[0], (TicketType) rows.get(0)[1]);
    }
    @PostMapping("/ownership-checks")
    @Transactional(readOnly = true)
    public Map<String, Object> ownership(@RequestBody JsonNode body) {
        fields(body, Set.of("subjectId", "ids"));
        if (!body.hasNonNull("subjectId") || !body.get("subjectId").isTextual() || !body.has("ids") || !body.get("ids").isArray() || body.get("ids").size() < 1 || body.get("ids").size() > 50) throw bad();
        UUID owner = uuid(body.get("subjectId").textValue());
        List<Map<String, Object>> results = new ArrayList<>();
        for (JsonNode node : body.get("ids")) {
            if (!node.isTextual()) throw bad();
            UUID id = uuid(node.textValue());
            boolean owned = tickets.findById(id).map(t -> owner.equals(t.getOwnerId())).orElse(false);
            results.add(Map.of("id", id, "owned", owned));
        }
        return Map.of("results", results);
    }
    private Map<String, Object> projection(Ticket t, TicketType type) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", t.getId()); result.put("eventId", t.getEventId()); result.put("registrationId", t.getRegistrationId());
        result.put("ticketTypeName", type.getName()); result.put("status", t.getStatus()); result.put("checkedInAt", t.getCheckedInAt());
        if (t.getTransferredAt() != null) {
            String email = t.getHolderEmail(); int at = email == null ? -1 : email.indexOf('@');
            if (at < 1 || at != email.lastIndexOf('@') || at == email.length() - 1) throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR);
            result.put("transferredAt", t.getTransferredAt()); result.put("recipientName", t.getHolderName()); result.put("recipientEmailMasked", email.substring(0, 1) + "***@" + email.substring(at + 1));
        }
        return result;
    }
}

