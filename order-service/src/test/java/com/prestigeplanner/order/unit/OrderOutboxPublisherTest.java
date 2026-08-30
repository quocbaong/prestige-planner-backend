package com.prestigeplanner.order.unit;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.order.entity.OutboxEvent;
import com.prestigeplanner.order.outbox.OrderOutboxClaimService;
import com.prestigeplanner.order.kafka.producer.OrderOutboxPublisher;
import com.prestigeplanner.order.repository.OutboxEventRepository;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

class OrderOutboxPublisherTest {
    @Test
    void successfulPublishMarksTheClaimedEventAfterKafkaAcknowledgment() {
        Fixture fixture = new Fixture();
        OutboxEvent event = event();
        when(fixture.claims.claimBatch(anyInt(), eq(50), anyString())).thenReturn(List.of(event));
        RecordMetadata metadata = new RecordMetadata(
                new TopicPartition("prestige-planner.order.events.v1", 0), 0, 1, 1L, 0, 0);
        SendResult<String, String> result = new SendResult<>(
                new ProducerRecord<>("prestige-planner.order.events.v1", "aggregate", "payload"), metadata);
        when(fixture.kafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(result));

        fixture.publisher.publishBatch();

        verify(fixture.repository).markPublished(eq(event.getEventId()), anyString());
        verify(fixture.repository, never()).markFailed(any(), anyString(), anyString(), any());
    }

    @Test
    void failedPublishRecordsRetryErrorAndDoesNotMarkPublished() {
        Fixture fixture = new Fixture();
        OutboxEvent event = event();
        when(fixture.claims.claimBatch(anyInt(), eq(50), anyString())).thenReturn(List.of(event));
        when(fixture.kafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));

        fixture.publisher.publishBatch();

        verify(fixture.repository, never()).markPublished(any(), anyString());
        verify(fixture.repository).markFailed(
                eq(event.getEventId()), anyString(), contains("broker down"), any(OffsetDateTime.class));
    }

    private static OutboxEvent event() {
        return OutboxEvent.builder()
                .eventId(UUID.randomUUID())
                .topic("prestige-planner.order.events.v1")
                .eventKey("aggregate")
                .eventType("registration.confirmed")
                .correlationId("corr-1")
                .payload(new ObjectMapper().createObjectNode().put("value", "test"))
                .occurredAt(OffsetDateTime.now())
                .attempts(0)
                .build();
    }

    private static final class Fixture {
        private final OrderOutboxClaimService claims = mock(OrderOutboxClaimService.class);
        private final OutboxEventRepository repository = mock(OutboxEventRepository.class);
        private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        private final Tracer tracer = mock(Tracer.class);
        private final Propagator propagator = mock(Propagator.class);
        private final Span.Builder spanBuilder = mock(Span.Builder.class);
        private final Span span = mock(Span.class);
        private final Tracer.SpanInScope scope = mock(Tracer.SpanInScope.class);
        private final OrderOutboxPublisher publisher;

        private Fixture() {
            when(tracer.spanBuilder()).thenReturn(spanBuilder);
            when(spanBuilder.name(anyString())).thenReturn(spanBuilder);
            when(spanBuilder.kind(any())).thenReturn(spanBuilder);
            when(spanBuilder.tag(anyString(), anyString())).thenReturn(spanBuilder);
            when(spanBuilder.start()).thenReturn(span);
            when(tracer.withSpan(span)).thenReturn(scope);
            publisher = new OrderOutboxPublisher(
                    new ObjectMapper(), kafka, tracer, propagator, claims, repository);
            ReflectionTestUtils.setField(publisher, "maxAttempts", 10);
            ReflectionTestUtils.setField(publisher, "notificationCommandsTopic", "prestige.notification.commands.v1");
        }
    }
}
