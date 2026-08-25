package com.prestigeplanner.event.unit;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.event.client.*;
import com.prestigeplanner.event.config.*;
import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.dto.response.*;
import com.prestigeplanner.event.kafka.consumer.EventMetricConsumer;
import com.prestigeplanner.event.outbox.EventOutboxPublisher;
import com.prestigeplanner.event.repository.EventRepository;

import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

class EventReliabilityTest {
    @Test
    void inboxMakesMetricConsumptionIdempotent() throws Exception {
        EventRepository repository = mock(EventRepository.class);
        UUID messageId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        when(repository.beginInbox(eq(messageId), eq("OrderCompleted"), anyString()))
                .thenReturn(true, false);
        EventMetricConsumer consumer = new EventMetricConsumer(repository, new ObjectMapper());
        String envelope =
                "{\"eventId\":\""
                        + messageId
                        + "\",\"eventType\":\"OrderCompleted\",\"correlationId\":\"c-1\",\"payload\":{\"eventId\":\""
                        + eventId
                        + "\"}}";
        consumer.consume(envelope);
        consumer.consume(envelope);
        verify(repository, times(1)).incrementMetric(eventId, "completed_count");
    }

    @Test
    void outboxMarksPublishedOnlyAfterKafkaAcknowledgement() {
        EventRepository repository = mock(EventRepository.class);
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        UUID id = UUID.randomUUID();
        when(repository.claimOutbox(anyString(), eq(50)))
                .thenReturn(
                        List.of(
                                Map.of(
                                        "event_id",
                                        id,
                                        "topic",
                                        "topic",
                                        "event_key",
                                        "key",
                                        "payload",
                                        "{}")));
        when(kafka.send("topic", "key", "{}")).thenReturn(CompletableFuture.completedFuture(null));
        EventOutboxPublisher publisher = new EventOutboxPublisher(repository, kafka);
        publisher.publishBatch();
        verify(repository).markOutboxPublished(eq(id), anyString());
        verify(repository, never()).markOutboxFailed(eq(id), anyString(), anyString(), anyInt());
    }

    @Test
    void outboxRetainsFailedMessagesForRetry() {
        EventRepository repository = mock(EventRepository.class);
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        UUID id = UUID.randomUUID();
        when(repository.claimOutbox(anyString(), eq(50)))
                .thenReturn(
                        List.of(
                                Map.of(
                                        "event_id",
                                        id,
                                        "topic",
                                        "topic",
                                        "event_key",
                                        "key",
                                        "payload",
                                        "{}")));
        CompletableFuture<org.springframework.kafka.support.SendResult<String, String>> failed =
                new CompletableFuture<>();
        failed.completeExceptionally(new IllegalStateException("broker unavailable"));
        when(kafka.send("topic", "key", "{}")).thenReturn(failed);
        new EventOutboxPublisher(repository, kafka).publishBatch();
        verify(repository)
                .markOutboxFailed(eq(id), anyString(), contains("broker unavailable"), anyInt());
        verify(repository, never()).markOutboxPublished(eq(id), anyString());
    }
}
