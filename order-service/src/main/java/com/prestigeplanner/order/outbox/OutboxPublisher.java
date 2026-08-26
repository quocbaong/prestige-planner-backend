package com.prestigeplanner.order.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
@ConditionalOnProperty(name = "prestigeplanner.order.persistence-enabled", havingValue = "true")
public class OutboxPublisher {
    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final KafkaTemplate<String, String> kafka;
    private final Tracer tracer;
    private final Propagator propagator;
    @Value("${prestigeplanner.order.notification-commands-topic:prestige.notification.commands.v1}")
    private String notificationCommandsTopic;

    public OutboxPublisher(
            JdbcTemplate jdbc,
            ObjectMapper objectMapper,
            KafkaTemplate<String, String> kafka,
            Tracer tracer,
            Propagator propagator) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.kafka = kafka;
        this.tracer = tracer;
        this.propagator = propagator;
    }

    @Scheduled(fixedDelayString = "${prestigeplanner.order.outbox-publisher-delay-ms:1000}")
    public void publishBatch() {
        List<OutboxRow> rows =
                jdbc.query(
                        """
SELECT event_id, topic, event_key, event_type, correlation_id, traceparent, payload::text, occurred_at
FROM outbox_event WHERE published_at IS NULL ORDER BY occurred_at LIMIT 50
""",
                        (rs, rowNum) -> mapRow(rs));
        for (OutboxRow row : rows) publish(row);
    }

    public void replay(UUID eventId) {
        List<OutboxRow> rows =
                jdbc.query(
                        """
SELECT event_id, topic, event_key, event_type, correlation_id, traceparent, payload::text, occurred_at
FROM outbox_event WHERE event_id = ?
""",
                        (rs, rowNum) -> mapRow(rs),
                        eventId);
        if (rows.isEmpty()) throw new IllegalArgumentException("Unknown sample event: " + eventId);
        send(rows.getFirst(), false);
    }

    private void publish(OutboxRow row) {
        send(row, true);
    }

    private void send(OutboxRow row, boolean markPublished) {
        Span span =
                extractParent(row)
                        .name(markPublished ? "outbox.publish" : "outbox.replay")
                        .kind(Span.Kind.PRODUCER)
                        .tag("messaging.destination.name", row.topic())
                        .start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            try {
                var envelope = objectMapper.createObjectNode();
                envelope.put("eventId", row.eventId().toString());
                envelope.put("eventType", row.eventType());
                envelope.put("schemaVersion", "v1");
                envelope.put("occurredAt", row.occurredAt().toString());
                envelope.put("producer", "order-service");
                envelope.put("correlationId", row.correlationId());
                envelope.put("aggregateId", row.key());
                envelope.set("payload", objectMapper.readTree(row.payload()));
                ProducerRecord<String, String> record =
                        new ProducerRecord<>(row.topic(), row.key(), envelope.toString());
                record.headers()
                        .add(
                                new RecordHeader(
                                        "eventId",
                                        row.eventId().toString().getBytes(StandardCharsets.UTF_8)));
                record.headers()
                        .add(
                                new RecordHeader(
                                        "eventType",
                                        row.eventType().getBytes(StandardCharsets.UTF_8)));
                record.headers()
                        .add(
                                new RecordHeader(
                                        "correlationId",
                                        row.correlationId().getBytes(StandardCharsets.UTF_8)));
                var result = kafka.send(record).get(10, TimeUnit.SECONDS);
                if ("registration.confirmed".equals(row.eventType())) {
                    ProducerRecord<String, String> notification = new ProducerRecord<>(
                            notificationCommandsTopic, row.key(), envelope.toString());
                    notification.headers().add(new RecordHeader(
                            "eventId", row.eventId().toString().getBytes(StandardCharsets.UTF_8)));
                    notification.headers().add(new RecordHeader(
                            "eventType", row.eventType().getBytes(StandardCharsets.UTF_8)));
                    notification.headers().add(new RecordHeader(
                            "correlationId", row.correlationId().getBytes(StandardCharsets.UTF_8)));
                    kafka.send(notification).get(10, TimeUnit.SECONDS);
                }
                if (markPublished) {
                    jdbc.update(
                            "UPDATE outbox_event SET published_at = now(), attempts = attempts + 1,"
                                + " last_error = NULL WHERE event_id = ? AND published_at IS NULL",
                            row.eventId());
                }
                log.info(
                        "phase2 outbox published eventId={} topic={} partition={} offset={}",
                        row.eventId(),
                        row.topic(),
                        result.getRecordMetadata().partition(),
                        result.getRecordMetadata().offset());
            } catch (Exception e) {
                span.error(e);
                if (markPublished)
                    jdbc.update(
                            "UPDATE outbox_event SET attempts = attempts + 1, last_error = ? WHERE"
                                    + " event_id = ?",
                            e.toString(),
                            row.eventId());
                log.error(
                        "phase2 outbox publish failed eventId={} topic={}",
                        row.eventId(),
                        row.topic(),
                        e);
                if (!markPublished)
                    throw new IllegalStateException(
                            "Cannot replay sample event " + row.eventId(), e);
            }
        } finally {
            span.end();
        }
    }

    private Span.Builder extractParent(OutboxRow row) {
        if (row.traceparent() == null || row.traceparent().isBlank()) return tracer.spanBuilder();
        return propagator.extract(
                Map.of("traceparent", row.traceparent()), (carrier, key) -> carrier.get(key));
    }

    private OutboxRow mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new OutboxRow(
                UUID.fromString(rs.getString("event_id")),
                rs.getString("topic"),
                rs.getString("event_key"),
                rs.getString("event_type"),
                rs.getString("correlation_id"),
                rs.getString("traceparent"),
                rs.getString("payload"),
                rs.getObject("occurred_at", java.time.OffsetDateTime.class));
    }

    private record OutboxRow(
            UUID eventId,
            String topic,
            String key,
            String eventType,
            String correlationId,
            String traceparent,
            String payload,
            java.time.OffsetDateTime occurredAt) {}
}
