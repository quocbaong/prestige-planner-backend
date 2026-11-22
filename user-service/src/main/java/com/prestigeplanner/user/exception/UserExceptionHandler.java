package com.prestigeplanner.user.exception;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

@RestControllerAdvice
public class UserExceptionHandler {
    @ExceptionHandler(com.prestigeplanner.user.service.RoleRevocationService.Blocked.class)
    ResponseEntity<?> blocked(com.prestigeplanner.user.service.RoleRevocationService.Blocked ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ex.result());
    }
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<?> status(ResponseStatusException ex, HttpServletRequest request) {
        return error(ex.getStatusCode(), code(ex.getStatusCode()), ex.getReason(), request, List.of());
    }
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<?> validation(MethodArgumentNotValidException ex, HttpServletRequest request) {
        var details = ex.getBindingResult().getFieldErrors().stream()
                .map(e -> e.getField() + ": " + e.getDefaultMessage()).toList();
        return error(HttpStatus.BAD_REQUEST, "USER_VALIDATION_FAILED", "Request validation failed", request, details);
    }
    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<?> denied(AccessDeniedException ex, HttpServletRequest request) {
        return error(HttpStatus.FORBIDDEN, "USER_ACCESS_DENIED", ex.getMessage(), request, List.of());
    }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<?> invalid(IllegalArgumentException ex, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, "USER_INVALID_REQUEST", ex.getMessage(), request, List.of());
    }
    @ExceptionHandler({org.springframework.http.converter.HttpMessageNotReadableException.class,
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
    ResponseEntity<?> malformed(Exception ex, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, "USER_INVALID_REQUEST", "Malformed request", request, List.of());
    }
    @ExceptionHandler(Exception.class)
    ResponseEntity<?> unexpected(Exception ex, HttpServletRequest request) {
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "USER_INTERNAL_ERROR", "Internal server error", request, List.of());
    }
    @ExceptionHandler({org.springframework.web.multipart.support.MissingServletRequestPartException.class,
            org.springframework.web.multipart.MaxUploadSizeExceededException.class})
    ResponseEntity<?> multipart(Exception ex, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, "USER_INVALID_REQUEST", "Hồ sơ hoặc tài liệu không hợp lệ", request, List.of());
    }
    private static ResponseEntity<?> error(HttpStatusCode status, String code, String message,
                                                   HttpServletRequest request, List<String> details) {
        if (request.getRequestURI().startsWith("/api/v1/users/me/upgrade-requests")) {
            String text = message == null ? "Yêu cầu không hợp lệ" : message;
            if ("Malformed request".equals(text)) text = "Hồ sơ hoặc tài liệu không hợp lệ";
            return ResponseEntity.status(status).body(java.util.Map.of("message", text));
        }
        return ResponseEntity.status(status).body(new ApiError(code,
                message == null ? "Request failed" : message, correlationId(request), details));
    }
    private static String correlationId(HttpServletRequest request) {
        String value = request.getHeader("X-Correlation-Id");
        return value == null || value.isBlank() ? UUID.randomUUID().toString() : value;
    }
    private static String code(HttpStatusCode status) {
        return switch (status.value()) {
            case 400 -> "USER_INVALID_REQUEST"; case 401 -> "AUTHENTICATION_REQUIRED";
            case 403 -> "USER_ACCESS_DENIED"; case 404 -> "USER_NOT_FOUND";
            case 409 -> "USER_CONFLICT"; default -> "USER_REQUEST_FAILED";
        };
    }
    public record ApiError(String code, String message, String correlationId, List<String> details) {}
}
