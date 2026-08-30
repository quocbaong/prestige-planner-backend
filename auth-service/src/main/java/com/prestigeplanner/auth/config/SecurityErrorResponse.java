package com.prestigeplanner.auth.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.*;
import org.springframework.http.*;
import java.io.IOException;
import java.util.*;

final class SecurityErrorResponse {
    private SecurityErrorResponse() {}
    static void write(ObjectMapper mapper, HttpServletRequest request, HttpServletResponse response,
                      HttpStatus status, String code, String message) throws IOException {
        String correlationId = Optional.ofNullable(request.getHeader("X-Correlation-Id"))
                .filter(v -> !v.isBlank()).orElseGet(() -> UUID.randomUUID().toString());
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader("X-Correlation-Id", correlationId);
        mapper.writeValue(response.getOutputStream(), Map.of("code", code, "message", message,
                "correlationId", correlationId, "details", List.of()));
    }
}
