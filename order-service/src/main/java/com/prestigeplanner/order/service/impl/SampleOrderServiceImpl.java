package com.prestigeplanner.order.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;
import com.prestigeplanner.order.service.*;

import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;

import lombok.RequiredArgsConstructor;

import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Service
@ConditionalOnProperty(name = "prestigeplanner.sample-flow.enabled", havingValue = "true")
@RequiredArgsConstructor
public class SampleOrderServiceImpl implements SampleOrderService {
    public static final String TOPIC = "prestige-planner.order-created.events.v1";
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final Tracer tracer;
    private final Propagator propagator;

    @Transactional
    @Override
    public SampleOrderCreatedResponse create(String description) {
        UUID orderId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        String correlationId =
                MDC.get("correlationId") == null
                        ? UUID.randomUUID().toString()
                        : MDC.get("correlationId");
        String traceparent = currentTraceparent();
        OffsetDateTime occurredAt = OffsetDateTime.now();
        String payload = json(Map.of("orderId", orderId.toString(), "description", description));

        jdbc.update(
                "INSERT INTO sample_order(id, description) VALUES (?, ?)", orderId, description);
        jdbc.update(
                """
INSERT INTO outbox_event(event_id, topic, event_key, event_type, correlation_id, traceparent, payload, occurred_at)
VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?)
""",
                eventId,
                TOPIC,
                orderId.toString(),
                "order.created",
                correlationId,
                traceparent,
                payload,
                occurredAt);
        String traceId =
                tracer.currentSpan() == null ? null : tracer.currentSpan().context().traceId();
        return new SampleOrderCreatedResponse(orderId, eventId, correlationId, traceId);
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize sample event", e);
        }
    }

    private String currentTraceparent() {
        if (tracer.currentSpan() == null) return null;
        Map<String, String> carrier = new HashMap<>();
        propagator.inject(
                tracer.currentSpan().context(),
                carrier,
                (target, key, value) -> target.put(key, value));
        return carrier.get("traceparent");
    }
}
