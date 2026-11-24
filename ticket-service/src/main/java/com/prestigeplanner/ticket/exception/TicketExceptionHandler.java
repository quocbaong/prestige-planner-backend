package com.prestigeplanner.ticket.exception;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

@RestControllerAdvice
public class TicketExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(TicketExceptionHandler.class);

    @ExceptionHandler(TicketConflictException.class)
    ResponseEntity<?> conflict(TicketConflictException ex, HttpServletRequest request) {
        if (ex.getFields().isEmpty()) return error(ex.getStatusCode(), ex.getCode(), ex.getReason(), request, List.of());
        var body = new java.util.LinkedHashMap<String, Object>();
        body.put("code", ex.getCode()); body.put("message", ex.getReason());
        body.put("correlationId", correlationId(request)); body.put("details", List.of());
        body.putAll(ex.getFields());
        return ResponseEntity.status(ex.getStatusCode()).body(body);
    }
    @ExceptionHandler(TicketWireException.class)
    ResponseEntity<java.util.Map<String, Object>> wire(TicketWireException ex, HttpServletRequest request) {
        var body = new java.util.LinkedHashMap<String, Object>();
        body.put("code", ex.getCode());
        body.put("message", ex.getReason());
        body.put("correlationId", correlationId(request));
        body.put("details", List.of());
        body.putAll(ex.getFields());
        return ResponseEntity.status(ex.getStatusCode()).body(body);
    }
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiError> status(ResponseStatusException ex, HttpServletRequest request) {
        return error(ex.getStatusCode(), code(ex.getStatusCode()), ex.getReason(), request, List.of());
    }
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> validation(MethodArgumentNotValidException ex, HttpServletRequest request) {
        var details = ex.getBindingResult().getFieldErrors().stream()
                .map(e -> e.getField() + ": " + e.getDefaultMessage()).toList();
        return error(HttpStatus.BAD_REQUEST, "TICKET_VALIDATION_FAILED", "Request validation failed", request, details);
    }
    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiError> denied(AccessDeniedException ex, HttpServletRequest request) {
        return error(HttpStatus.FORBIDDEN, "TICKET_ACCESS_DENIED", ex.getMessage(), request, List.of());
    }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ApiError> invalid(IllegalArgumentException ex, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, "TICKET_INVALID_REQUEST", ex.getMessage(), request, List.of());
    }
    @ExceptionHandler({org.springframework.http.converter.HttpMessageNotReadableException.class,
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
    ResponseEntity<ApiError> malformed(Exception ex, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, "TICKET_INVALID_REQUEST", "Malformed request", request, List.of());
    }
    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> unexpected(Exception ex, HttpServletRequest request) {
        // Spring's own web errors (wrong method, unknown path, unsupported media type...) carry their
        // status and are the caller's mistake: answer that status, not a 500.
        if (ex instanceof org.springframework.web.ErrorResponse spring) {
            var answer = error(spring.getStatusCode(), code(spring.getStatusCode()), spring.getBody().getDetail(), request, List.of());
            return ResponseEntity.status(answer.getStatusCode()).headers(spring.getHeaders()).body(answer.getBody());
        }
        log.error("Unhandled exception for {} {}", request.getMethod(), request.getRequestURI(), ex);
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "TICKET_INTERNAL_ERROR", "Internal server error", request, List.of());
    }
    private static ResponseEntity<ApiError> error(HttpStatusCode status, String code, String message,
                                                   HttpServletRequest request, List<String> details) {
        return ResponseEntity.status(status).body(new ApiError(code,
                message == null ? "Request failed" : message, correlationId(request), details));
    }
    private static String correlationId(HttpServletRequest request) {
        String value = request.getHeader("X-Correlation-Id");
        return value == null || value.isBlank() ? UUID.randomUUID().toString() : value;
    }
    private static String code(HttpStatusCode status) {
        return switch (status.value()) {
            case 400 -> "TICKET_INVALID_REQUEST"; case 401 -> "AUTHENTICATION_REQUIRED";
            case 403 -> "TICKET_ACCESS_DENIED"; case 404 -> "TICKET_NOT_FOUND";
            case 405 -> "TICKET_METHOD_NOT_ALLOWED";
            case 409 -> "TICKET_CONFLICT"; case 503 -> "TICKET_DEPENDENCY_UNAVAILABLE";
            default -> "TICKET_REQUEST_FAILED";
        };
    }
    public record ApiError(String code, String message, String correlationId, List<String> details) {}
}
