package com.eventhub.web.advice;

import java.util.Map;

public record ErrorResponse(
        String code,
        String message,
        String correlationId,
        Map<String, Object> details
) {
}
