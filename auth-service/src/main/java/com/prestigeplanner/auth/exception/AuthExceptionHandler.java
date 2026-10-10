package com.prestigeplanner.auth.exception;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

@RestControllerAdvice
@Slf4j
public class AuthExceptionHandler {
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiError> status(ResponseStatusException ex, HttpServletRequest request) {
        return error(ex.getStatusCode(), code(ex.getStatusCode()), ex.getReason(), request, List.of());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> validation(MethodArgumentNotValidException ex, HttpServletRequest request) {
        List<String> details = ex.getBindingResult().getFieldErrors().stream()
                .map(e -> e.getField() + ": " + e.getDefaultMessage()).toList();
        return error(HttpStatus.BAD_REQUEST, "AUTH_VALIDATION_FAILED", "Request validation failed", request, details);
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiError> denied(AccessDeniedException ex, HttpServletRequest request) {
        return error(HttpStatus.FORBIDDEN, "AUTH_ACCESS_DENIED", ex.getMessage(), request, List.of());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ApiError> invalid(IllegalArgumentException ex, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, "AUTH_INVALID_REQUEST", ex.getMessage(), request, List.of());
    }

    @ExceptionHandler({org.springframework.http.converter.HttpMessageNotReadableException.class,
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
    ResponseEntity<ApiError> malformed(Exception ex, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, "AUTH_INVALID_REQUEST", "Malformed request", request, List.of());
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> unexpected(Exception ex, HttpServletRequest request) {
        log.error("Unhandled exception for URI [{}]: {}", request.getRequestURI(), ex.getMessage(), ex);
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "AUTH_INTERNAL_ERROR", "Internal server error: " + ex.getMessage(), request, List.of());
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
            case 400 -> "AUTH_INVALID_REQUEST";
            case 401 -> "AUTHENTICATION_REQUIRED";
            case 403 -> "AUTH_ACCESS_DENIED";
            case 404 -> "AUTH_RESOURCE_NOT_FOUND";
            case 409 -> "AUTH_CONFLICT";
            default -> "AUTH_REQUEST_FAILED";
        };
    }

    public record ApiError(String code, String message, String correlationId, List<String> details) {}
}
