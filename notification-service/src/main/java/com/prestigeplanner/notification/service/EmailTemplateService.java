package com.prestigeplanner.notification.service;

import org.springframework.stereotype.Service;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class EmailTemplateService {
    private final SpringTemplateEngine engine;
    public EmailTemplateService(SpringTemplateEngine engine) { this.engine = engine; }

    public String render(String template, Map<String, Object> variables) {
        var context = new Context();
        if (variables != null) {
            variables.forEach((name, value) -> context.setVariable(name, normalize(name, value)));
        }
        return engine.process("email/" + template, context);
    }

    /** JSONB stores java.time values as strings; restore known template temporal values before Thymeleaf runs. */
    private Object normalize(String name, Object value) {
        if (!"event".equals(name) || !(value instanceof Map<?, ?> source)) return value;
        Map<String, Object> event = new LinkedHashMap<>();
        source.forEach((key, item) -> event.put(String.valueOf(key), item));
        Object startDate = event.get("startDate");
        if (startDate instanceof String text && !text.isBlank()) {
            try { event.put("startDate", Instant.parse(text)); } catch (Exception ignored) { }
        }
        return event;
    }
}
