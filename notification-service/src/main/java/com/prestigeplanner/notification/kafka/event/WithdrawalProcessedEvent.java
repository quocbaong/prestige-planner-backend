package com.prestigeplanner.notification.kafka.event;

import java.math.BigDecimal;
import java.util.UUID;

public record WithdrawalProcessedEvent(
        UUID requestId,
        UUID organizerId,
        String organizerEmail,
        BigDecimal amount,
        String bankName,
        String bankAccount,
        String accountOwner,
        String status,
        String adminNote) {
}
