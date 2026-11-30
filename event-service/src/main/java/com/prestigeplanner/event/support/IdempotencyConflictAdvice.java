package com.prestigeplanner.event.support;

import com.prestigeplanner.event.config.CorrelationContext;
import com.prestigeplanner.event.controller.OrganizerEventController;
import com.prestigeplanner.event.controller.ScheduleController;
import com.prestigeplanner.event.controller.TimelineController;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.List;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = {
        OrganizerEventController.class, ScheduleController.class, TimelineController.class
})
public class IdempotencyConflictAdvice {
    @ExceptionHandler(IdempotencyGuard.Conflict.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    Error conflict(IdempotencyGuard.Conflict exception) {
        return new Error("IDEMPOTENCY_CONFLICT", exception.getMessage(),
                CorrelationContext.current(), List.of());
    }

    record Error(String code, String message, String correlationId, List<String> details) {}
}
