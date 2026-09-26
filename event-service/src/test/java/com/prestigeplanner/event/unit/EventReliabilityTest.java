package com.prestigeplanner.event.unit;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.event.entity.EventOutboxEvent;
import com.prestigeplanner.event.kafka.consumer.EventMetricConsumer;
import com.prestigeplanner.event.kafka.producer.EventOutboxPublisher;
import com.prestigeplanner.event.repository.EventInboxRepository;
import com.prestigeplanner.event.repository.EventOutboxRepository;
import com.prestigeplanner.event.service.EventMetricsService;

import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

class EventReliabilityTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void inboxMakesMetricConsumptionIdempotentAndPreservesCorrelationMetadata() throws Exception {
        EventInboxRepository inbox = mock(EventInboxRepository.class);
        EventMetricsService metrics = mock(EventMetricsService.class);
        UUID messageId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        when(inbox.begin(eq(messageId), eq("OrderCompleted"), eq("c-1")))
                .thenReturn(true, false);
        EventMetricConsumer consumer = new EventMetricConsumer(inbox, metrics, mapper);
        String envelope = "{\"eventId\":\"" + messageId
                + "\",\"eventType\":\"OrderCompleted\",\"correlationId\":\"c-1\",\"payload\":{\"eventId\":\""
                + eventId + "\"}}";

        consumer.consume(envelope);
        consumer.consume(envelope);

        verify(inbox, times(2)).begin(messageId, "OrderCompleted", "c-1");
        // The column is asserted by name: the consumer still owns the event type -> counter
        // mapping, the service owns only what to do with the column it is handed.
        verify(metrics, times(1)).increment(eventId, "completed_count");
    }

    @Test
    void outboxMarksPublishedOnlyAfterKafkaAcknowledgementAndKeepsContract() throws Exception {
        EventOutboxRepository repository = mock(EventOutboxRepository.class);
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        UUID id = UUID.randomUUID();
        EventOutboxEvent event = event(id, "prestige-planner.event.events.v1", "aggregate-key", "EventPublished");
        when(repository.claimBatch(anyString(), eq(10), any(), eq(50))).thenReturn(List.of(event));
        when(kafka.send("prestige-planner.event.events.v1", "aggregate-key", "{}"))
                .thenReturn(CompletableFuture.completedFuture((SendResult<String, String>) null));

        new EventOutboxPublisher(repository, kafka).publishBatch();

        verify(kafka).send("prestige-planner.event.events.v1", "aggregate-key", "{}");
        verify(repository).markPublished(eq(id), anyString());
        verify(repository, never()).markFailed(any(), anyString(), anyString(), anyInt());
    }

    @Test
    void failedPublishIsReleasedForRetryAndIsNotMarkedPublished() {
        EventOutboxRepository repository = mock(EventOutboxRepository.class);
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        UUID id = UUID.randomUUID();
        EventOutboxEvent event = event(id, "topic", "key", "EventPublished");
        when(repository.claimBatch(anyString(), eq(10), any(), eq(50))).thenReturn(List.of(event));
        CompletableFuture<SendResult<String, String>> failed = new CompletableFuture<>();
        failed.completeExceptionally(new IllegalStateException("broker unavailable"));
        when(kafka.send("topic", "key", "{}")).thenReturn(failed);

        new EventOutboxPublisher(repository, kafka).publishBatch();

        verify(repository).markFailed(eq(id), anyString(), contains("broker unavailable"), eq(10));
        verify(repository, never()).markPublished(any(), anyString());
    }

    @Test
    void invitationPublishWaitsForBothEventAndNotificationAcknowledgements() {
        EventOutboxRepository repository = mock(EventOutboxRepository.class);
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        UUID id = UUID.randomUUID();
        EventOutboxEvent event = event(id, "event-topic", "key", "invitation.created");
        when(repository.claimBatch(anyString(), eq(10), any(), eq(50))).thenReturn(List.of(event));
        when(kafka.send(anyString(), eq("key"), eq("{}")))
                .thenReturn(CompletableFuture.completedFuture((SendResult<String, String>) null));

        new EventOutboxPublisher(repository, kafka).publishBatch();

        verify(kafka).send("event-topic", "key", "{}");
        verify(kafka).send("prestige.notification.commands.v1", "key", "{}");
        verify(repository).markPublished(eq(id), anyString());
    }

    private EventOutboxEvent event(UUID id, String topic, String key, String type) {
        return EventOutboxEvent.builder()
                .eventId(id).topic(topic).eventKey(key).eventType(type)
                .payload(mapper.createObjectNode()).build();
    }
}
