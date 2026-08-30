package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.entity.PaymentOutboxEvent;
import com.prestigeplanner.payment.outbox.PaymentOutboxClaimService;
import com.prestigeplanner.payment.kafka.producer.PaymentOutboxPublisher;
import com.prestigeplanner.payment.repository.PaymentOutboxRepository;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PaymentOutboxPublisherTest {
    private final PaymentOutboxClaimService claims = mock(PaymentOutboxClaimService.class);
    private final PaymentOutboxRepository repository = mock(PaymentOutboxRepository.class);
    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final PaymentOutboxPublisher publisher = new PaymentOutboxPublisher(claims, repository, kafka, "payment.events");

    @Test
    void successfulPublishMarksOnlyAfterKafkaAcknowledgment() {
        UUID eventId = UUID.randomUUID();
        UUID aggregateId = UUID.randomUUID();
        PaymentOutboxEvent event = event(eventId, aggregateId);
        when(claims.claim()).thenReturn(new PaymentOutboxClaimService.ClaimedBatch("claim-1", List.of(event)));
        when(kafka.send("payment.events", aggregateId.toString(), "{\"eventId\":\"1\"}"))
                .thenReturn(CompletableFuture.completedFuture(null));

        publisher.publishBatch();

        verify(repository).markPublished(eventId, "claim-1");
    }

    @Test
    void failedPublishSchedulesRetryAndRecordsError() {
        UUID eventId = UUID.randomUUID();
        UUID aggregateId = UUID.randomUUID();
        PaymentOutboxEvent event = event(eventId, aggregateId);
        when(claims.claim()).thenReturn(new PaymentOutboxClaimService.ClaimedBatch("claim-2", List.of(event)));
        when(kafka.send(any(), any(), any())).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));

        publisher.publishBatch();

        verify(repository).markFailed(eq(eventId), eq("claim-2"),
                org.mockito.ArgumentMatchers.argThat(error -> error.contains("broker down")), any());
    }

    @Test
    void claimServiceClaimsRowsInOneRepositoryTransactionBoundary() {
        PaymentOutboxRepository claimRepository = mock(PaymentOutboxRepository.class);
        PaymentOutboxEvent event = event(UUID.randomUUID(), UUID.randomUUID());
        when(claimRepository.lockPendingBatch(10, 50)).thenReturn(List.of(event));
        when(claimRepository.markClaimed(any(), eq("claim"))).thenReturn(1);
        com.prestigeplanner.payment.outbox.PaymentOutboxClaimService claimService =
                new com.prestigeplanner.payment.outbox.PaymentOutboxClaimService(claimRepository, 10, 50);

        PaymentOutboxClaimService.ClaimedBatch batch = claimService.claim();

        verify(claimRepository).lockPendingBatch(10, 50);
        verify(claimRepository).markClaimed(eq(List.of(event.getEventId())), eq(batch.claimId()));
    }

    private static PaymentOutboxEvent event(UUID eventId, UUID aggregateId) {
        return PaymentOutboxEvent.builder().eventId(eventId).aggregateId(aggregateId)
                .payload(new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("eventId", "1"))
                .attempts(0).build();
    }
}
