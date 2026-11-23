package com.prestigeplanner.order.repository;

import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;

import java.math.BigDecimal;
import java.util.*;

public interface RegistrationRepositoryCustom {
    UUID insert(
            UUID eventId, UUID attendeeId, RegisterEventRequest r, BigDecimal total, String status);

    UUID insert(
            UUID eventId,
            UUID attendeeId,
            String name,
            String email,
            RegisterEventRequest r,
            BigDecimal total,
            String status,
            TicketQuoteResponse quote);

    UUID insertWithIdempotency(
            UUID eventId,
            UUID attendeeId,
            String name,
            String email,
            RegisterEventRequest r,
            BigDecimal total,
            TicketQuoteResponse quote,
            String key,
            String hash);

    Map<String, Object> registration(UUID id);

    List<Map<String, Object>> byAttendee(UUID id);

    List<Map<String, Object>> byEvent(UUID id);

    Optional<Map<String, Object>> idempotency(UUID attendeeId, String key);

    void markIdempotency(UUID attendeeId, String key, String status);

    String storedOrderHash(Map<String, Object> r);

    List<TicketSelectionRequest> items(UUID registrationId);

    int confirm(UUID id);

    int cancel(UUID id);
    /**
     * Ends a registration whose booking failed part-way, in its own transaction: the row was inserted
     * on one (see {@link #insert}), so the failed request's rollback cannot remove it. Its idempotency
     * claim goes too, so the attendee's retry with the same key starts a new booking instead of
     * resolving to this cancelled one.
     */
    int cancelAbandoned(UUID id);

    /**
     * Records that money has to go back to the attendee for a registration that is no longer payable.
     * Idempotent: a redelivered payment event must not create a second work item.
     */
    void refundRequired(UUID registrationId, BigDecimal amount, String reason);

    void outbox(
            UUID eventId,
            UUID aggregateId,
            String eventType,
            Map<String, Object> payload,
            String correlationId,
            String topic);

    OrderMetricsResponse metrics(UUID eventId);

    List<OrderRegistrationReportRowResponse> reportRegistrations(UUID eventId);

    List<OrderItemReportRowResponse> reportItems(UUID eventId);

}
