package com.prestigeplanner.event.config;

import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.dto.response.*;

import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.UUID;

public final class CorrelationContext {
    private CorrelationContext() {}

    public static String current() {
        if (RequestContextHolder.getRequestAttributes()
                instanceof ServletRequestAttributes attributes) {
            String value = attributes.getRequest().getHeader("X-Correlation-Id");
            if (value != null && !value.isBlank()) return value;
        }
        return UUID.randomUUID().toString();
    }
}
