package com.prestigeplanner.order.kafka.consumer;

import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;
import com.prestigeplanner.order.service.SampleOrderService;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "prestigeplanner.sample-flow.enabled", havingValue = "true")
public class InboxConsumer {
    private final JdbcTemplate jdbc;

    public InboxConsumer(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @KafkaListener(topics = SampleOrderService.TOPIC, groupId = "order-sample-inbox")
    @Transactional
    public void consume(ConsumerRecord<String, String> record) {
        String eventIdHeader = header(record, "eventId");
        UUID eventId = UUID.fromString(eventIdHeader);
        String eventType = header(record, "eventType");
        String correlationId = header(record, "correlationId");
        MDC.put("correlationId", correlationId);
        try {
            int inserted =
                    jdbc.update(
                            "INSERT INTO inbox_event(event_id, event_type, correlation_id) VALUES"
                                    + " (?, ?, ?) ON CONFLICT (event_id) DO NOTHING",
                            eventId,
                            eventType,
                            correlationId);
            if (inserted == 0) {
                jdbc.update(
                        "UPDATE inbox_event SET delivery_count = delivery_count + 1 WHERE event_id"
                                + " = ?",
                        eventId);
                org.slf4j.LoggerFactory.getLogger(InboxConsumer.class)
                        .info("phase2 inbox duplicate ignored eventId={}", eventId);
                return;
            }
            UUID orderId = UUID.fromString(record.key());
            jdbc.update(
                    "INSERT INTO sample_order_side_effect(source_event_id, order_id, effect) VALUES"
                            + " (?, ?, ?)",
                    eventId,
                    orderId,
                    "ORDER_CREATED_CONSUMED");
            org.slf4j.LoggerFactory.getLogger(InboxConsumer.class)
                    .info(
                            "phase2 inbox side effect applied eventId={} orderId={}",
                            eventId,
                            orderId);
        } finally {
            MDC.remove("correlationId");
        }
    }

    private String header(ConsumerRecord<String, String> record, String name) {
        var header = record.headers().lastHeader(name);
        return header == null ? "" : new String(header.value(), StandardCharsets.UTF_8);
    }
}
