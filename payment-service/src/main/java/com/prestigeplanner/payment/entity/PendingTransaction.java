package com.prestigeplanner.payment.entity;

import java.math.BigDecimal;
import java.util.UUID;

public record PendingTransaction(UUID organizerId, BigDecimal amount) {}
