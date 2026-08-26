package com.prestigeplanner.notification.dto.email;

import java.math.BigDecimal;

public record WithdrawalRequestEmailSnapshot(
        String id,
        BigDecimal amount,
        String bankName,
        String bankAccount,
        String accountOwner,
        String adminNote) {
}
