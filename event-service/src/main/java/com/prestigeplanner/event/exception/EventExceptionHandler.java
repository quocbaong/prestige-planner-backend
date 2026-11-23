package com.prestigeplanner.event.exception;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.prestigeplanner.event.config.CorrelationContext;
import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.dto.response.*;

import org.springframework.http.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.security.access.AccessDeniedException;

import java.util.List;

@RestControllerAdvice
class EventExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(EventExceptionHandler.class);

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

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiError> denied(AccessDeniedException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ApiError("EVENT_ACCESS_DENIED", ex.getMessage(),
                        CorrelationContext.current(), List.of()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ApiError> invalid(IllegalArgumentException ex) {
        return ResponseEntity.badRequest()
                .body(new ApiError("EVENT_INVALID_REQUEST", ex.getMessage(),
                        CorrelationContext.current(), List.of()));
    }

    @ExceptionHandler({org.springframework.http.converter.HttpMessageNotReadableException.class,
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
    ResponseEntity<ApiError> malformed(Exception ex) {
        return ResponseEntity.badRequest()
                .body(new ApiError("EVENT_INVALID_REQUEST", "Malformed request",
                        CorrelationContext.current(), List.of()));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> unexpected(Exception ex, HttpServletRequest request) {
        // Spring's own web errors (wrong method, unknown path, unsupported media type...) carry their
        // status and are the caller's mistake: answer that status, not a 500.
        if (ex instanceof org.springframework.web.ErrorResponse spring)
            return ResponseEntity.status(spring.getStatusCode()).headers(spring.getHeaders())
                    .body(new ApiError(code(spring.getStatusCode()), spring.getBody().getDetail(),
                            CorrelationContext.current(), List.of()));
        log.error("Unhandled exception for {} {}", request.getMethod(), request.getRequestURI(), ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new ApiError("EVENT_INTERNAL_ERROR", "Internal server error",
                        CorrelationContext.current(), List.of()));
    }

    private static String code(HttpStatusCode status) {
        return switch (status.value()) {
            case 400 -> "EVENT_INVALID_REQUEST";
            case 401 -> "AUTHENTICATION_REQUIRED";
            case 403 -> "EVENT_ACCESS_DENIED";
            case 404 -> "EVENT_NOT_FOUND";
            case 405 -> "EVENT_METHOD_NOT_ALLOWED";
            case 409 -> "EVENT_INVALID_STATE";
            case 503 -> "EVENT_DEPENDENCY_UNAVAILABLE";
            default -> "EVENT_REQUEST_FAILED";
        };
    }

    record ApiError(String code, String message, String correlationId, List<String> details) {}
}
