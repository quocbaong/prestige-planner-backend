package com.prestigeplanner.event.controller;

import com.prestigeplanner.event.dto.response.ObligationsResponse;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.repository.EventRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/internal/events")
public class EventObligationsController {
    private final EventRepository repository;
    private final byte[] expectedToken;

    EventObligationsController(EventRepository repository,
            @Value("${prestigeplanner.event.compatibility-token}") String expectedToken) {
        this.repository = repository;
        this.expectedToken = expectedToken.getBytes(StandardCharsets.UTF_8);
    }

    @GetMapping("/obligations")
    ObligationsResponse obligations(@RequestParam UUID organizerId,
            @RequestHeader(value = "X-Service-Token", required = false) String token) {
        if (token == null || !MessageDigest.isEqual(expectedToken, token.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Invalid service credential");
        }
        List<Event> events = repository.findOpenObligations(organizerId, Instant.now());
        if (events.isEmpty()) {
            return new ObligationsResponse(true, List.of());
        }
        List<ObligationsResponse.Item> items = events.stream()
                .map(e -> new ObligationsResponse.Item(e.getId(), e.getTitle(), e.getStatus(), e.getEndDate()))
                .toList();
        int count = items.size();
        return new ObligationsResponse(false, List.of(new ObligationsResponse.Blocker(
                "event-service", "OPEN_EVENTS", "Còn " + count + " sự kiện chưa kết thúc", count, items)));
    }
}
