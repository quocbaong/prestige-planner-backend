package com.prestigeplanner.payment.entity;

import java.math.BigDecimal;
import java.util.UUID;

/** JDBC persistence model for the existing balance projection; this is not a ledger. */
public record OrganizerFinanceBalance(UUID organizerId, BigDecimal totalRevenue,
                                      BigDecimal availableBalance) {}
