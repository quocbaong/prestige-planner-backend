package com.prestigeplanner.event.exception;

import com.prestigeplanner.event.config.CorrelationContext;
import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.dto.response.*;

import org.springframework.http.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@RestControllerAdvice
class EventExceptionHandler {
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiError> status(ResponseStatusException ex) {
        HttpStatusCode status = ex.getStatusCode();
        return ResponseEntity.status(status)
                .body(
                        new ApiError(
                                code(status),
                                ex.getReason(),
                                CorrelationContext.current(),
                                List.of()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> validation(MethodArgumentNotValidException ex) {
        List<String> details =
                ex.getBindingResult().getFieldErrors().stream()
                        .map(e -> e.getField() + ": " + e.getDefaultMessage())
                        .toList();
        return ResponseEntity.badRequest()
                .body(
                        new ApiError(
                                "EVENT_VALIDATION_FAILED",
                                "Request validation failed",
                                CorrelationContext.current(),
                                details));
    }

    private static String code(HttpStatusCode status) {
        return switch (status.value()) {
            case 400 -> "EVENT_INVALID_REQUEST";
            case 401 -> "AUTHENTICATION_REQUIRED";
            case 403 -> "EVENT_ACCESS_DENIED";
            case 404 -> "EVENT_NOT_FOUND";
            case 409 -> "EVENT_INVALID_STATE";
            case 503 -> "EVENT_DEPENDENCY_UNAVAILABLE";
            default -> "EVENT_REQUEST_FAILED";
        };
    }

    record ApiError(String code, String message, String correlationId, List<String> details) {}
}
