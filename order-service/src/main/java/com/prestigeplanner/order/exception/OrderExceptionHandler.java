package com.prestigeplanner.order.exception;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

@RestControllerAdvice
public class OrderExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(OrderExceptionHandler.class);

    @ExceptionHandler(OrderApiException.class)
    ResponseEntity<?> coded(OrderApiException ex, HttpServletRequest request) {
        if (ex.getFields().isEmpty()) {
            return error(ex.getStatusCode(), ex.getCode(), ex.getReason(), request, List.of());
        }
        var body = new java.util.LinkedHashMap<String, Object>();
        body.put("code", ex.getCode());
        body.put("message", ex.getReason() == null ? "Request failed" : ex.getReason());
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
        return error(HttpStatus.BAD_REQUEST, "ORDER_VALIDATION_FAILED", "Request validation failed", request, details);
    }
    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiError> denied(AccessDeniedException ex, HttpServletRequest request) {
        return error(HttpStatus.FORBIDDEN, "ORDER_ACCESS_DENIED", ex.getMessage(), request, List.of());
    }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ApiError> invalid(IllegalArgumentException ex, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, "ORDER_INVALID_REQUEST", ex.getMessage(), request, List.of());
    }
    @ExceptionHandler({org.springframework.http.converter.HttpMessageNotReadableException.class,
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
    ResponseEntity<ApiError> malformed(Exception ex, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, "ORDER_INVALID_REQUEST", "Malformed request", request, List.of());
    }
    @ExceptionHandler(EmptyResultDataAccessException.class)
    ResponseEntity<ApiError> missing(EmptyResultDataAccessException ex, HttpServletRequest request) {
        return error(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Registration not found", request, List.of());
    }
    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ApiError> duplicate(DataIntegrityViolationException ex, HttpServletRequest request) {
        return error(HttpStatus.CONFLICT, "ORDER_CONFLICT_DUPLICATE", "Request conflicts with existing data", request, List.of());
    }
    @ExceptionHandler(IdempotencyClaimLostException.class)
    ResponseEntity<ApiError> claimRaced(IdempotencyClaimLostException ex, HttpServletRequest request) {
        return error(HttpStatus.CONFLICT, "IDEMPOTENCY_IN_PROGRESS", "An identical request is already being processed", request, List.of());
    }
    /**
     * Bug 12: ticket-service or payment-service answered too slowly, could not be reached, or failed
     * with a 5xx. The booking was compensated before this point, so the attendee can simply retry: a
     * 503 says that, where a 500 said "our bug". A downstream 4xx is still a 500, since it means
     * order-service sent something wrong.
     */
    @ExceptionHandler({org.springframework.web.client.ResourceAccessException.class,
            org.springframework.web.client.HttpServerErrorException.class})
    ResponseEntity<ApiError> dependencyUnavailable(Exception ex, HttpServletRequest request) {
        log.warn("Dependency unavailable for {} {}", request.getMethod(), request.getRequestURI(), ex);
        return error(HttpStatus.SERVICE_UNAVAILABLE, "ORDER_DEPENDENCY_UNAVAILABLE",
                "Hệ thống đang bận, vui lòng thử lại", request, List.of());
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
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "ORDER_INTERNAL_ERROR", "Internal server error", request, List.of());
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
            case 400 -> "ORDER_INVALID_REQUEST"; case 401 -> "AUTHENTICATION_REQUIRED";
            case 403 -> "ORDER_ACCESS_DENIED"; case 404 -> "ORDER_NOT_FOUND";
            case 405 -> "ORDER_METHOD_NOT_ALLOWED";
            case 409 -> "ORDER_CONFLICT"; case 502, 503 -> "ORDER_DEPENDENCY_UNAVAILABLE";
            default -> "ORDER_REQUEST_FAILED";
        };
    }
    public record ApiError(String code, String message, String correlationId, List<String> details) {}
}
