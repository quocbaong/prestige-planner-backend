package com.prestigeplanner.payment.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Payment-owned withdrawal request; organizer and processor IDs are opaque UUIDs. */
public record WithdrawalRequest(UUID id, UUID organizerId, BigDecimal amount,
                                String bankAccount, String bankName, String accountOwner,
                                String status, Instant requestedAt, Instant processedAt) {}
