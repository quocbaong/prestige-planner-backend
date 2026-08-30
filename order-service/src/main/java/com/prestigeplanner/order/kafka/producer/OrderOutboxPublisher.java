package com.prestigeplanner.order.kafka.producer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.order.entity.OutboxEvent;
import com.prestigeplanner.order.kafka.event.KafkaEventEnvelope;
import com.prestigeplanner.order.outbox.OrderOutboxClaimService;
import com.prestigeplanner.order.repository.OutboxEventRepository;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
@ConditionalOnProperty(name = "prestigeplanner.order.persistence-enabled", havingValue = "true")
public class OrderOutboxPublisher {
    private static final Logger log = LoggerFactory.getLogger(OrderOutboxPublisher.class);

    private final ObjectMapper objectMapper;
    private final KafkaTemplate<String, String> kafka;
    private final Tracer tracer;
    private final Propagator propagator;
    private final OrderOutboxClaimService claimService;
    private final OutboxEventRepository outboxEvents;
    private final String claimId = OrderOutboxClaimService.newClaimId();

    @Value("${prestigeplanner.order.notification-commands-topic:prestige.notification.commands.v1}")
    private String notificationCommandsTopic;

    @Value("${prestigeplanner.order.outbox-max-attempts:10}")
    private int maxAttempts;

    public OrderOutboxPublisher(
            ObjectMapper objectMapper,
            KafkaTemplate<String, String> kafka,
            Tracer tracer,
            Propagator propagator,
            OrderOutboxClaimService claimService,
            OutboxEventRepository outboxEvents) {
        this.objectMapper = objectMapper;
        this.kafka = kafka;
        this.tracer = tracer;
        this.propagator = propagator;
        this.claimService = claimService;
        this.outboxEvents = outboxEvents;
    }

    @Scheduled(fixedDelayString = "${prestigeplanner.order.outbox-publisher-delay-ms:1000}")
    public void publishBatch() {
        List<OutboxEvent> rows = claimService.claimBatch(maxAttempts, 50, claimId);
        for (OutboxEvent row : rows) send(row, true);
    }

    public void replay(UUID eventId) {
        OutboxEvent row = outboxEvents.findById(eventId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown sample event: " + eventId));
        send(row, false);
    }

    private void send(OutboxEvent row, boolean markPublished) {
        Span span = extractParent(row)
                .name(markPublished ? "outbox.publish" : "outbox.replay")
                .kind(Span.Kind.PRODUCER)
                .tag("messaging.destination.name", row.getTopic())
                .start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            try {
                var envelope = new KafkaEventEnvelope<>(
                        row.getEventId(),
                        row.getEventType(),
                        "v1",
                        row.getOccurredAt().toString(),
                        "order-service",
                        row.getCorrelationId(),
                        row.getEventKey(),
                        row.getPayload());
                String message = objectMapper.writeValueAsString(envelope);
                ProducerRecord<String, String> record =
                        new ProducerRecord<>(row.getTopic(), row.getEventKey(), message);
                addHeaders(record, row);
                var result = kafka.send(record).get(10, TimeUnit.SECONDS);
                if ("registration.confirmed".equals(row.getEventType())) {
                    ProducerRecord<String, String> notification =
                            new ProducerRecord<>(notificationCommandsTopic, row.getEventKey(), message);
                    addHeaders(notification, row);
                    kafka.send(notification).get(10, TimeUnit.SECONDS);
                }
                if (markPublished) outboxEvents.markPublished(row.getEventId(), claimId);
                log.info(
                        "outbox published eventId={} topic={} partition={} offset={}",
                        row.getEventId(), row.getTopic(), result.getRecordMetadata().partition(),
                        result.getRecordMetadata().offset());
            } catch (Exception e) {
                span.error(e);
                if (markPublished) {
                    long delay = Math.min(300, 1L << Math.min(row.getAttempts(), 8));
                    outboxEvents.markFailed(
                            row.getEventId(), claimId, e.toString(),
                            OffsetDateTime.now().plusSeconds(delay));
                }
                log.error(
                        "outbox publish failed eventId={} topic={}",
                        row.getEventId(), row.getTopic(), e);
                if (!markPublished)
                    throw new IllegalStateException("Cannot replay sample event " + row.getEventId(), e);
            }
        } finally {
            span.end();
        }
    }

    private void addHeaders(ProducerRecord<String, String> record, OutboxEvent row) {
        record.headers().add(new RecordHeader(
                "eventId", row.getEventId().toString().getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader(
                "eventType", row.getEventType().getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader(
                "correlationId", row.getCorrelationId().getBytes(StandardCharsets.UTF_8)));
    }

    private Span.Builder extractParent(OutboxEvent row) {
        if (row.getTraceparent() == null || row.getTraceparent().isBlank()) return tracer.spanBuilder();
        return propagator.extract(
                Map.of("traceparent", row.getTraceparent()), (carrier, key) -> carrier.get(key));
    }
}
