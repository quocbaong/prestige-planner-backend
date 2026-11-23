package com.prestigeplanner.payment.exception;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

@RestControllerAdvice
public class PaymentExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(PaymentExceptionHandler.class);

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiError> accessDenied(AccessDeniedException exception, HttpServletRequest request) {
        return error(HttpStatus.FORBIDDEN, "PAYMENT_ACCESS_DENIED", exception.getMessage(), request, List.of());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> invalidRequest(MethodArgumentNotValidException exception, HttpServletRequest request) {
        List<String> details = exception.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage()).toList();
        return error(HttpStatus.BAD_REQUEST, "PAYMENT_VALIDATION_FAILED", "Request validation failed", request, details);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ApiError> invalidOperation(IllegalArgumentException exception, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, "PAYMENT_INVALID_OPERATION", exception.getMessage(), request, List.of());
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiError> status(ResponseStatusException exception, HttpServletRequest request) {
        return error(exception.getStatusCode(), code(exception.getStatusCode()), exception.getReason(), request, List.of());
    }

    @ExceptionHandler({org.springframework.http.converter.HttpMessageNotReadableException.class,
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
    ResponseEntity<ApiError> malformed(Exception exception, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, "PAYMENT_INVALID_REQUEST", "Malformed request", request, List.of());
    }

    @ExceptionHandler(org.springframework.web.bind.MissingServletRequestParameterException.class)
    ResponseEntity<ApiError> missingParameter(org.springframework.web.bind.MissingServletRequestParameterException exception,
                                              HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, "PAYMENT_INVALID_REQUEST", "Missing request parameter", request,
                List.of(exception.getParameterName() + ": required"));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> unexpected(Exception exception, HttpServletRequest request) {
        // Spring's own web errors (wrong method, unknown path, unsupported media type...) carry their
        // status and are the caller's mistake: answer that status, not a 500.
        if (exception instanceof org.springframework.web.ErrorResponse spring) {
            var answer = error(spring.getStatusCode(), code(spring.getStatusCode()), spring.getBody().getDetail(), request, List.of());
            return ResponseEntity.status(answer.getStatusCode()).headers(spring.getHeaders()).body(answer.getBody());
        }
        log.error("Unhandled exception for {} {}", request.getMethod(), request.getRequestURI(), exception);
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "PAYMENT_INTERNAL_ERROR", "Internal server error", request, List.of());
    }

    private static ResponseEntity<ApiError> error(HttpStatusCode status, String code, String message,
                                                   HttpServletRequest request, List<String> details) {
        String correlationId = request.getHeader("X-Correlation-Id");
        if (correlationId == null || correlationId.isBlank()) correlationId = UUID.randomUUID().toString();
        return ResponseEntity.status(status).body(new ApiError(code,
                message == null ? "Request failed" : message, correlationId, details));
    }

    private static String code(HttpStatusCode status) {
        return switch (status.value()) {
            case 400 -> "PAYMENT_INVALID_REQUEST"; case 401 -> "AUTHENTICATION_REQUIRED";
            case 403 -> "PAYMENT_ACCESS_DENIED"; case 404 -> "PAYMENT_NOT_FOUND";
            case 405 -> "PAYMENT_METHOD_NOT_ALLOWED";
            case 409 -> "PAYMENT_CONFLICT"; case 503 -> "PAYMENT_DEPENDENCY_UNAVAILABLE";
            default -> "PAYMENT_REQUEST_FAILED";
        };
    }

    public record ApiError(String code, String message, String correlationId, List<String> details) {}
}
