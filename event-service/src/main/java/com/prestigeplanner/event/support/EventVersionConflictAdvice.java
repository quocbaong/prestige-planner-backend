package com.prestigeplanner.event.support;

import com.prestigeplanner.event.config.CorrelationContext;
import com.prestigeplanner.event.controller.OrganizerEventController;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.List;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = OrganizerEventController.class)
public class EventVersionConflictAdvice {
    @ExceptionHandler(Conflict.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    Error conflict(Conflict exception) {
        return new Error("VERSION_CONFLICT", exception.getMessage(),
                CorrelationContext.current(), List.of());
    }

    public static final class Conflict extends RuntimeException {
        public Conflict() {
            super("Event was updated elsewhere. Reload it before saving.");
        }
    }

    record Error(String code, String message, String correlationId, List<String> details) {}
}
