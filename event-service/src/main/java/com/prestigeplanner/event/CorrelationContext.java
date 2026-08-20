package com.prestigeplanner.event;

import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.UUID;

final class CorrelationContext {
    private CorrelationContext() {}
    static String current() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            String value=attributes.getRequest().getHeader("X-Correlation-Id");
            if(value!=null&&!value.isBlank())return value;
        }
        return UUID.randomUUID().toString();
    }
}
