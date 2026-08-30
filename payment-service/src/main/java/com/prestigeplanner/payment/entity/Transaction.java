package com.prestigeplanner.payment.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Payment-owned transaction row with opaque external UUID references. */
public record Transaction(UUID id, UUID userId, UUID organizerId, UUID eventId,
                          UUID registrationId, String type, String status,
                          BigDecimal amount, BigDecimal fee, Instant createdAt) {}
