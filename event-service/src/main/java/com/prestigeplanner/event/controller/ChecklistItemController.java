package com.prestigeplanner.event.controller;

import com.prestigeplanner.event.config.CorrelationContext;
import com.prestigeplanner.event.config.Identity;
import com.prestigeplanner.event.dto.request.ChecklistItemRequest;
import com.prestigeplanner.event.dto.response.ChecklistItemResponse;
import com.prestigeplanner.event.service.ChecklistItemService;
import com.prestigeplanner.event.support.IdempotencyGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/organizer/events/{eventId}/checklist-items")
@RequiredArgsConstructor
public class ChecklistItemController {
    private final ChecklistItemService items;

    @GetMapping
    List<ChecklistItemResponse> list(Authentication authentication, @PathVariable UUID eventId) {
        return items.findOwned(eventId, Identity.user(authentication));
    }

    @PostMapping
    ResponseEntity<ChecklistItemResponse> create(
            Authentication authentication, @PathVariable UUID eventId,
            @RequestBody ChecklistItemRequest.Create request,
            @RequestHeader(name = IdempotencyGuard.HEADER, required = false) String key) {
        var result = items.create(eventId, Identity.user(authentication), request, key);
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
                .body(result.resource());
    }

    @PutMapping("/{id}")
    ChecklistItemResponse update(Authentication authentication, @PathVariable UUID eventId,
            @PathVariable UUID id, @RequestBody ChecklistItemRequest request) {
        return items.update(eventId, id, Identity.user(authentication), request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(Authentication authentication, @PathVariable UUID eventId, @PathVariable UUID id) {
        items.delete(eventId, id, Identity.user(authentication));
    }

    @ExceptionHandler(IdempotencyGuard.Conflict.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    ConflictError conflict(IdempotencyGuard.Conflict exception) {
        return new ConflictError("IDEMPOTENCY_CONFLICT", exception.getMessage(),
                CorrelationContext.current(), List.of());
    }

    record ConflictError(String code, String message, String correlationId, List<String> details) {}
}
