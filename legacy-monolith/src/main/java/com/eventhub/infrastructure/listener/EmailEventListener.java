package com.eventhub.infrastructure.listener;

import com.eventhub.domain.event.WithdrawalProcessedEvent;
import com.eventhub.infrastructure.notification.NotificationServiceClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

@Slf4j
@Component
@ConditionalOnProperty(name = "notification.events-enabled", havingValue = "true")
@RequiredArgsConstructor
public class EmailEventListener {
    private final NotificationServiceClient notifications;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void handleWithdrawalProcessed(WithdrawalProcessedEvent event) {
        try {
            var request = event.request(); var organizer = event.organizer();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("requestId", request.getId()); payload.put("amount", request.getAmount()); payload.put("bankName", request.getBankName());
            payload.put("bankAccount", request.getBankAccount()); payload.put("accountOwner", request.getAccountOwner()); payload.put("adminNote", request.getAdminNote());
            payload.put("status", request.getStatus().name()); payload.put("organizerId", organizer.getId()); payload.put("organizerEmail", organizer.getEmail());
            UUID stableEventId = UUID.nameUUIDFromBytes(("withdrawal-processed:" + request.getId()).getBytes(StandardCharsets.UTF_8));
            notifications.event(Map.of("eventId", stableEventId, "eventType", "withdrawal.processed", "correlationId", request.getId().toString(), "occurredAt", Instant.now(), "payload", payload));
        } catch (Exception ex) { log.error("Withdrawal email relay failed after commit", ex); }
    }
}
