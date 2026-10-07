package com.prestigeplanner.order.exception;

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
    @ExceptionHandler(OrderApiException.class)
    ResponseEntity<ApiError> coded(OrderApiException ex, HttpServletRequest request) {
        return error(ex.getStatusCode(), ex.getCode(), ex.getReason(), request, List.of());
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
    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> unexpected(Exception ex, HttpServletRequest request) {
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
            case 409 -> "ORDER_CONFLICT"; case 502, 503 -> "ORDER_DEPENDENCY_UNAVAILABLE";
            default -> "ORDER_REQUEST_FAILED";
        };
    }
    public record ApiError(String code, String message, String correlationId, List<String> details) {}
}
