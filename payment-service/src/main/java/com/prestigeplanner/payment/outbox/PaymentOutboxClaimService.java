package com.prestigeplanner.payment.outbox;

import com.prestigeplanner.payment.entity.PaymentOutboxEvent;
import com.prestigeplanner.payment.repository.PaymentOutboxRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class PaymentOutboxClaimService {
    private final PaymentOutboxRepository repository;
    private final int maxAttempts;
    private final int batchSize;

    public PaymentOutboxClaimService(PaymentOutboxRepository repository,
                                     @Value("${prestigeplanner.payment.outbox-max-attempts:10}") int maxAttempts,
                                     @Value("${prestigeplanner.payment.outbox-batch-size:50}") int batchSize) {
        this.repository = repository;
        this.maxAttempts = maxAttempts;
        this.batchSize = batchSize;
    }

    @Transactional
    public ClaimedBatch claim() {
        String claimId = UUID.randomUUID().toString();
        List<PaymentOutboxEvent> events = repository.lockPendingBatch(maxAttempts, batchSize);
        if (!events.isEmpty()) {
            repository.markClaimed(events.stream().map(PaymentOutboxEvent::getEventId).toList(), claimId);
        }
        return new ClaimedBatch(claimId, events);
    }

    public record ClaimedBatch(String claimId, List<PaymentOutboxEvent> events) { }
}
