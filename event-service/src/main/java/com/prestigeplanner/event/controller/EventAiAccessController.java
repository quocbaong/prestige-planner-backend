package com.prestigeplanner.event.controller;
import com.prestigeplanner.event.dto.request.EventAccessDecisionRequest;
import com.prestigeplanner.event.dto.request.EventAccessDecisionRequest.Action;
import com.prestigeplanner.event.dto.response.EventAccessDecisionResponse;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.repository.EventRepository;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
@RestController
@RequestMapping("/api/v1/internal/ai-read")
public class EventAiAccessController {
    private final EventRepository events;
    public EventAiAccessController(EventRepository events) { this.events = events; }
    @PostMapping("/event-access-decisions")
    public EventAccessDecisionResponse decide(@Valid @RequestBody EventAccessDecisionRequest request) {
        Instant checkedAt = Instant.now();
        if (request.action() == Action.RAG_READ_PUBLIC) {
            return events.publicById(request.eventId()).map(event -> allow(request, event, "PUBLIC", null, checkedAt))
                    .orElseGet(() -> deny(request, "NOT_AVAILABLE", checkedAt));
        }
        return events.findById(request.eventId()).map(event -> {
            if (event.getOrganizerId() == null || !event.getOrganizerId().toString().equals(request.actingUserRef()))
                return deny(request, "NOT_OWNER", checkedAt);
            String visibility = events.publicById(request.eventId()).isPresent() ? "PUBLIC" : "NOT_PUBLIC";
            return allow(request, event, visibility, event.getOrganizerId().toString(), checkedAt);
        }).orElseGet(() -> deny(request, "NOT_AVAILABLE", checkedAt));
    }
    private EventAccessDecisionResponse allow(EventAccessDecisionRequest request, Event event, String visibility, String owner, Instant checkedAt) {
        return new EventAccessDecisionResponse(request.eventId(), request.action(), true, null, visibility, owner, event.getUpdatedAt().toString(), checkedAt);
    }
    private EventAccessDecisionResponse deny(EventAccessDecisionRequest request, String reason, Instant checkedAt) {
        return new EventAccessDecisionResponse(request.eventId(), request.action(), false, reason, "NOT_PUBLIC", null, "0", checkedAt);
    }
    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    ResponseEntity<Map<String, Object>> invalidRequest() {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(Map.of("code", "VALIDATION_ERROR", "message", "Invalid request", "correlationId", UUID.randomUUID().toString(), "details", List.of()));
    }
}
