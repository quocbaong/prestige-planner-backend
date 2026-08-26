package com.prestigeplanner.order.outbox;

import com.prestigeplanner.order.entity.OutboxEvent;
import com.prestigeplanner.order.repository.OutboxEventRepository;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
@ConditionalOnProperty(name = "prestigeplanner.order.persistence-enabled", havingValue = "true")
public class OrderOutboxClaimService {
    private final OutboxEventRepository outboxEvents;

    public OrderOutboxClaimService(OutboxEventRepository outboxEvents) {
        this.outboxEvents = outboxEvents;
    }

    @Transactional
    public List<OutboxEvent> claimBatch(int maxAttempts, int batchSize, String claimId) {
        List<OutboxEvent> rows = outboxEvents.lockPendingBatch(maxAttempts, batchSize);
        if (rows.isEmpty()) return rows;
        outboxEvents.markClaimed(
                rows.stream().map(OutboxEvent::getEventId).toList(), claimId);
        return rows;
    }

    public static String newClaimId() {
        return UUID.randomUUID().toString();
    }
}
