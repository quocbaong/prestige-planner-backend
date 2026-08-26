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

    Map<String, Object> registration(UUID eventId, UUID attendeeId);

    List<Map<String, Object>> byAttendee(UUID id);

    List<Map<String, Object>> byEvent(UUID id);

    Optional<Map<String, Object>> idempotency(UUID attendeeId, String key);

    void markIdempotency(UUID attendeeId, String key, String status);

    String storedOrderHash(Map<String, Object> r);

    List<TicketSelectionRequest> items(UUID registrationId);

    int confirm(UUID id);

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

    void checkpoint(String key, long source, long destination, String status);
}
