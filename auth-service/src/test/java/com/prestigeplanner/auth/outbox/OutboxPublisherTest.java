package com.prestigeplanner.auth.outbox;

import com.prestigeplanner.auth.kafka.producer.AuthOutboxPublisher;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.auth.entity.AuthOutboxEvent;
import com.prestigeplanner.auth.repository.AuthOutboxRepository;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OutboxPublisherTest {
    @Test
    void successfulOtpPublishPreservesTopicKeyAndPayload() throws Exception {
        AuthOutboxRepository outbox = mock(AuthOutboxRepository.class);
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        AuthOutboxEvent event = event("auth.otp.requested");
        when(outbox.claimBatch(eq("publisher-1"), eq(10), any(Instant.class), eq(50)))
                .thenReturn(List.of(event));
        when(kafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));
        when(outbox.markPublished(event.getEventId(), "publisher-1")).thenReturn(1);

        publisher(outbox, kafka, "publisher-1").publish();

        verify(kafka).send("notification-commands", event.getAggregateId().toString(), event.getPayload().toString());
        verify(outbox).markPublished(event.getEventId(), "publisher-1");
        verify(outbox, never()).recordFailure(any(), anyString(), anyString());
    }

    @Test
    void stalledBrokerCannotBlockTheScheduledPublishIndefinitely() throws Exception {
        AuthOutboxRepository outbox = mock(AuthOutboxRepository.class);
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        @SuppressWarnings("unchecked")
        CompletableFuture<SendResult<String, String>> stalled = mock(CompletableFuture.class);
        AuthOutboxEvent event = event("auth.otp.requested");
        when(outbox.claimBatch(eq("publisher-1"), eq(10), any(Instant.class), eq(50)))
                .thenReturn(List.of(event));
        when(kafka.send(anyString(), anyString(), anyString())).thenReturn(stalled);

        publisher(outbox, kafka, "publisher-1").publish();

        verify(stalled).get(10, TimeUnit.SECONDS);
    }

    @Test
    void identityEventUsesIdentityTopicWithoutChangingEventContract() throws Exception {
        AuthOutboxRepository outbox = mock(AuthOutboxRepository.class);
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        AuthOutboxEvent event = event("UserRegistered");
        when(outbox.claimBatch(eq("publisher-1"), eq(10), any(Instant.class), eq(50)))
                .thenReturn(List.of(event));
        when(kafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));
        when(outbox.markPublished(event.getEventId(), "publisher-1")).thenReturn(1);

        publisher(outbox, kafka, "publisher-1").publish();

        verify(kafka).send("identity-events", event.getAggregateId().toString(), event.getPayload().toString());
        verify(kafka, never()).send(eq("notification-commands"), anyString(), anyString());
    }

    @Test
    void failedPublishRecordsErrorAndNextPollRetriesIt() throws Exception {
        AuthOutboxRepository outbox = mock(AuthOutboxRepository.class);
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        AuthOutboxEvent event = event("UserRegistered");
        when(outbox.claimBatch(eq("publisher-1"), eq(10), any(Instant.class), eq(50)))
                .thenReturn(List.of(event), List.of(event));
        CompletableFuture<SendResult<String, String>> failed = new CompletableFuture<>();
        failed.completeExceptionally(new IllegalStateException("broker unavailable"));
        when(kafka.send(anyString(), anyString(), anyString()))
                .thenReturn(failed, CompletableFuture.completedFuture(null));
        when(outbox.recordFailure(eq(event.getEventId()), eq("publisher-1"), anyString())).thenReturn(1);
        when(outbox.markPublished(event.getEventId(), "publisher-1")).thenReturn(1);

        AuthOutboxPublisher publisher = publisher(outbox, kafka, "publisher-1");
        publisher.publish();
        publisher.publish();

        verify(outbox).recordFailure(eq(event.getEventId()), eq("publisher-1"), contains("broker unavailable"));
        verify(outbox).markPublished(event.getEventId(), "publisher-1");
        verify(kafka, times(2)).send("identity-events", event.getAggregateId().toString(), event.getPayload().toString());
    }

    @Test
    void publisherUsesStaleClaimWindowWhenPolling() {
        AuthOutboxRepository outbox = mock(AuthOutboxRepository.class);
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        when(outbox.claimBatch(eq("publisher-1"), eq(10), any(Instant.class), eq(50)))
                .thenReturn(List.of());

        publisher(outbox, kafka, "publisher-1").publish();

        verify(outbox).claimBatch(eq("publisher-1"), eq(10), any(Instant.class), eq(50));
    }

    @Test
    void concurrentPublisherClaimsOnlyTheBatchReturnedByItsRepositoryClaim() throws Exception {
        AuthOutboxRepository outbox = mock(AuthOutboxRepository.class);
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        AuthOutboxEvent event = event("UserRegistered");
        when(outbox.claimBatch(anyString(), anyInt(), any(Instant.class), eq(50)))
                .thenReturn(List.of(event), List.of());
        when(kafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));
        when(outbox.markPublished(any(), anyString())).thenReturn(1);

        publisher(outbox, kafka, "publisher-1").publish();
        publisher(outbox, kafka, "publisher-2").publish();

        verify(kafka, times(1)).send("identity-events", event.getAggregateId().toString(), event.getPayload().toString());
    }

    private static AuthOutboxPublisher publisher(AuthOutboxRepository outbox,
                                              KafkaTemplate<String, String> kafka,
                                              String publisherId) {
        return new AuthOutboxPublisher(outbox, kafka, "identity-events", "notification-commands",
                50, 10, Duration.ofMinutes(5), publisherId);
    }

    private static AuthOutboxEvent event(String eventType) {
        UUID eventId = UUID.randomUUID();
        return AuthOutboxEvent.builder()
                .eventId(eventId)
                .eventType(eventType)
                .aggregateId(UUID.randomUUID())
                .payload(new ObjectMapper().createObjectNode()
                        .put("eventId", eventId.toString())
                        .put("eventType", eventType))
                .occurredAt(Instant.now())
                .attempts(0)
                .build();
    }
}
