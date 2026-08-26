package com.prestigeplanner.order.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.prestigeplanner.order.entity.OutboxEvent;
import com.prestigeplanner.order.outbox.OrderOutboxClaimService;
import com.prestigeplanner.order.repository.OutboxEventRepository;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

class OrderOutboxClaimServiceTest {
    @Test
    void claimBatchMarksRowsBeforeReturningToPublisher() {
        OutboxEventRepository repository = mock(OutboxEventRepository.class);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        when(repository.lockPendingBatch(10, 50)).thenReturn(
                List.of(OutboxEvent.builder().eventId(first).build(),
                        OutboxEvent.builder().eventId(second).build()));
        OrderOutboxClaimService service = new OrderOutboxClaimService(repository);

        assertThat(service.claimBatch(10, 50, "publisher-1"))
                .extracting(OutboxEvent::getEventId)
                .containsExactly(first, second);
        verify(repository).markClaimed(List.of(first, second), "publisher-1");
    }

    @Test
    void emptyClaimDoesNotIssueAClaimUpdate() {
        OutboxEventRepository repository = mock(OutboxEventRepository.class);
        when(repository.lockPendingBatch(10, 50)).thenReturn(List.of());

        new OrderOutboxClaimService(repository).claimBatch(10, 50, "publisher-1");

        verify(repository, never()).markClaimed(anyList(), anyString());
    }
}
