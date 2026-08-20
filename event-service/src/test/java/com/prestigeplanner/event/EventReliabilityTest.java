package com.prestigeplanner.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class EventReliabilityTest {
    @Test
    void inboxMakesMetricConsumptionIdempotent() throws Exception {
        EventRepository repository=mock(EventRepository.class);UUID messageId=UUID.randomUUID();UUID eventId=UUID.randomUUID();
        when(repository.beginInbox(eq(messageId),eq("OrderCompleted"),anyString())).thenReturn(true,false);
        EventMetricConsumer consumer=new EventMetricConsumer(repository,new ObjectMapper());
        String envelope="{\"eventId\":\""+messageId+"\",\"eventType\":\"OrderCompleted\",\"correlationId\":\"c-1\",\"payload\":{\"eventId\":\""+eventId+"\"}}";
        consumer.consume(envelope);consumer.consume(envelope);
        verify(repository,times(1)).incrementMetric(eventId,"completed_count");
    }

    @Test
    void outboxMarksPublishedOnlyAfterKafkaAcknowledgement() {
        EventRepository repository=mock(EventRepository.class);KafkaTemplate<String,String> kafka=mock(KafkaTemplate.class);UUID id=UUID.randomUUID();
        when(repository.claimOutbox(anyString(),eq(50))).thenReturn(List.of(Map.of("event_id",id,"topic","topic","event_key","key","payload","{}")));
        when(kafka.send("topic","key","{}")).thenReturn(CompletableFuture.completedFuture(null));
        EventOutboxPublisher publisher=new EventOutboxPublisher(repository,kafka);publisher.publishBatch();
        verify(repository).markOutboxPublished(eq(id),anyString());verify(repository,never()).markOutboxFailed(eq(id),anyString(),anyString(),anyInt());
    }

    @Test
    void outboxRetainsFailedMessagesForRetry() {
        EventRepository repository=mock(EventRepository.class);KafkaTemplate<String,String> kafka=mock(KafkaTemplate.class);UUID id=UUID.randomUUID();
        when(repository.claimOutbox(anyString(),eq(50))).thenReturn(List.of(Map.of("event_id",id,"topic","topic","event_key","key","payload","{}")));
        CompletableFuture<org.springframework.kafka.support.SendResult<String,String>> failed=new CompletableFuture<>();failed.completeExceptionally(new IllegalStateException("broker unavailable"));when(kafka.send("topic","key","{}")).thenReturn(failed);
        new EventOutboxPublisher(repository,kafka).publishBatch();
        verify(repository).markOutboxFailed(eq(id),anyString(),contains("broker unavailable"),anyInt());verify(repository,never()).markOutboxPublished(eq(id),anyString());
    }
}
