package com.eventhub.web.controller;

import com.eventhub.domain.entity.Event;
import com.eventhub.domain.entity.TicketType;
import com.eventhub.exception.ResourceNotFoundException;
import com.eventhub.repository.EventRepository;
import com.eventhub.repository.TicketTypeRepository;
import com.eventhub.service.EventShadowService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.Map;
import java.util.List;
import java.util.LinkedHashMap;

@RestController
@RequestMapping("/api/v1/internal/event-compatibility")
@RequiredArgsConstructor
public class EventCompatibilityController {
    private final TicketTypeRepository ticketTypeRepository;
    private final EventShadowService eventShadowService;

    @Value("${event.compatibility-token:local-phase5-compatibility-token}")
    private String expectedToken;

    @PostMapping("/events/{eventId}/ensure-default-ticket")
    @Transactional
    public ResponseEntity<Map<String,Object>> ensureDefaultTicket(@PathVariable UUID eventId,
                                                    @RequestHeader("X-Service-Token") String token,
                                                    @RequestHeader("X-Organizer-Id") UUID organizerId) {
        if (!MessageDigest.isEqual(expectedToken.getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8))) {
            return ResponseEntity.status(403).build();
        }
        Event event = eventShadowService.ensure(eventId,organizerId);
        var tickets=ticketTypeRepository.findByEventIdOrderByCreatedAtAsc(eventId);
        if (tickets.isEmpty()) {
            TicketType ticket = new TicketType();
            ticket.setEvent(event);
            ticket.setName("Vé Phổ Thông");
            ticket.setPrice(BigDecimal.ZERO);
            ticket.setTotalQuantity(100);
            ticket.setSoldQuantity(0);
            ticket.setMaxPerOrder(5);
            ticket.setIsActive(true);
            ticketTypeRepository.save(ticket);
            tickets=java.util.List.of(ticket);
        }
        TicketType ticket=tickets.get(0);
        return ResponseEntity.ok(snapshot(ticket));
    }

    @GetMapping("/events/{eventId}/ticket-types")
    public ResponseEntity<List<Map<String,Object>>> ticketTypes(@PathVariable UUID eventId,
                                                                 @RequestHeader("X-Service-Token") String token) {
        if (!valid(token)) return ResponseEntity.status(403).build();
        List<Map<String,Object>> body=ticketTypeRepository.findByEventIdOrderByCreatedAtAsc(eventId)
                .stream().map(this::snapshot).toList();
        return ResponseEntity.ok(body);
    }

    private boolean valid(String token) {
        return MessageDigest.isEqual(expectedToken.getBytes(StandardCharsets.UTF_8),token.getBytes(StandardCharsets.UTF_8));
    }

    private Map<String,Object> snapshot(TicketType ticket) {
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("id",ticket.getId());result.put("name",ticket.getName());result.put("description",ticket.getDescription());
        result.put("price",ticket.getPrice());result.put("totalQuantity",ticket.getTotalQuantity());result.put("soldQuantity",ticket.getSoldQuantity());
        result.put("maxPerOrder",ticket.getMaxPerOrder());result.put("active",ticket.getIsActive());result.put("updatedAt",ticket.getUpdatedAt());
        return result;
    }
}
