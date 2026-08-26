package com.prestigeplanner.order.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;
import com.prestigeplanner.order.entity.OutboxEvent;
import com.prestigeplanner.order.entity.OrderIdempotency;
import com.prestigeplanner.order.entity.Registration;
import com.prestigeplanner.order.entity.RegistrationItem;
import com.prestigeplanner.order.exception.DuplicateRegistrationException;
import com.prestigeplanner.order.exception.IdempotencyClaimLostException;
import com.prestigeplanner.order.validation.CanonicalTicketLines;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.stream.Collectors;

@Service
@ConditionalOnProperty(name = "prestigeplanner.order.persistence-enabled", havingValue = "true")
@Transactional
public class RegistrationRepositoryCustomImpl implements RegistrationRepositoryCustom {
    private final RegistrationRepository registrations;
    private final RegistrationItemRepository itemsRepository;
    private final OrderIdempotencyRepository idempotencies;
    private final OutboxEventRepository outboxEvents;
    private final MigrationCheckpointRepository checkpoints;
    private final ObjectMapper objectMapper;

    public RegistrationRepositoryCustomImpl(
            @org.springframework.context.annotation.Lazy RegistrationRepository registrations,
            RegistrationItemRepository itemsRepository,
            OrderIdempotencyRepository idempotencies,
            OutboxEventRepository outboxEvents,
            MigrationCheckpointRepository checkpoints,
            ObjectMapper objectMapper) {
        this.registrations = registrations;
        this.itemsRepository = itemsRepository;
        this.idempotencies = idempotencies;
        this.outboxEvents = outboxEvents;
        this.checkpoints = checkpoints;
        this.objectMapper = objectMapper;
    }

    @Override
    public UUID insert(UUID eventId, UUID attendeeId, RegisterEventRequest request, BigDecimal total, String status) {
        return insert(eventId, attendeeId, null, null, request, total, status, null);
    }

    @Override
    public UUID insert(
            UUID eventId,
            UUID attendeeId,
            String name,
            String email,
            RegisterEventRequest request,
            BigDecimal total,
            String status,
            TicketQuoteResponse quote) {
        return insertRegistration(eventId, attendeeId, name, email, request, total, status, quote);
    }

    @Override
    public UUID insertWithIdempotency(
            UUID eventId,
            UUID attendeeId,
            String name,
            String email,
            RegisterEventRequest request,
            BigDecimal total,
            TicketQuoteResponse quote,
            String key,
            String hash) {
        if (idempotencies.insertIfAbsent(attendeeId, key, hash) != 1)
            throw new IdempotencyClaimLostException();
        UUID id = insertRegistration(eventId, attendeeId, name, email, request, total, "PENDING", quote);
        idempotencies.attachRegistration(attendeeId, key, id);
        return id;
    }

    private UUID insertRegistration(
            UUID eventId,
            UUID attendeeId,
            String name,
            String email,
            RegisterEventRequest request,
            BigDecimal total,
            String status,
            TicketQuoteResponse quote) {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        Registration registration = Registration.builder()
                .id(id)
                .eventId(eventId)
                .attendeeId(attendeeId)
                .attendeeName(name)
                .attendeeEmail(email)
                .status(status)
                .totalAmount(total)
                .discountAmount(BigDecimal.ZERO)
                .finalAmount(total)
                .couponCode(request.getCouponCode())
                .notes(request.getNotes())
                .createdAt(now)
                .updatedAt(now)
                .build();
        try {
            registrations.saveAndFlush(registration);
        } catch (DataIntegrityViolationException e) {
            if (isConstraint(e, "uq_registration_event_attendee"))
                throw new DuplicateRegistrationException(e);
            throw e;
        }
        Map<UUID, BigDecimal> prices = quote == null || quote.getTickets() == null
                ? Map.of()
                : quote.getTickets().stream().collect(Collectors.toMap(
                        TicketQuoteLineResponse::getTicketTypeId,
                        TicketQuoteLineResponse::getPrice,
                        (a, b) -> a));
        List<RegistrationItem> items = CanonicalTicketLines.normalize(request.getTickets()).stream()
                .map(selection -> RegistrationItem.builder()
                        .id(UUID.randomUUID())
                        .registrationId(id)
                        .ticketTypeId(selection.getTicketTypeId())
                        .quantity(selection.getQuantity())
                        .unitPrice(prices.getOrDefault(selection.getTicketTypeId(), BigDecimal.ZERO))
                        .createdAt(now)
                        .build())
                .toList();
        itemsRepository.saveAll(items);
        return id;
    }

    @Override
    public Map<String, Object> registration(UUID id) {
        return registrations.findById(id).map(this::registrationMap)
                .orElseThrow(() -> new EmptyResultDataAccessException(1));
    }

    @Override
    public Map<String, Object> registration(UUID eventId, UUID attendeeId) {
        return registrations.findByEventIdAndAttendeeId(eventId, attendeeId)
                .map(this::registrationMap).orElse(null);
    }

    @Override
    public List<Map<String, Object>> byAttendee(UUID id) {
        return registrations.findByAttendeeIdOrderByCreatedAtDesc(id).stream()
                .map(this::registrationMap).toList();
    }

    @Override
    public List<Map<String, Object>> byEvent(UUID id) {
        return registrations.findByEventIdOrderByCreatedAtDesc(id).stream()
                .map(this::registrationMap).toList();
    }

    @Override
    public Optional<Map<String, Object>> idempotency(UUID attendeeId, String key) {
        return idempotencies.findByAttendeeIdAndIdempotencyKey(attendeeId, key)
                .map(this::idempotencyMap);
    }

    @Override
    public void markIdempotency(UUID attendeeId, String key, String status) {
        if (key != null) idempotencies.updateStatus(attendeeId, key, status);
    }

    @Override
    public String storedOrderHash(Map<String, Object> registration) {
        return CanonicalTicketLines.orderHash(
                uuid(registration.get("attendee_id")),
                uuid(registration.get("event_id")),
                items(uuid(registration.get("id"))),
                (String) registration.get("coupon_code"),
                (String) registration.get("notes"));
    }

    @Override
    public List<TicketSelectionRequest> items(UUID registrationId) {
        return itemsRepository.findByRegistrationIdOrderByTicketTypeIdAsc(registrationId).stream()
                .map(item -> new TicketSelectionRequest(item.getTicketTypeId(), item.getQuantity()))
                .toList();
    }

    @Override
    public int confirm(UUID id) {
        return registrations.confirm(id, Instant.now());
    }

    @Override
    public void outbox(
            UUID eventId,
            UUID aggregateId,
            String eventType,
            Map<String, Object> payload,
            String correlationId,
            String topic) {
        try {
            outboxEvents.save(OutboxEvent.builder()
                    .eventId(eventId)
                    .topic(topic)
                    .eventKey(aggregateId.toString())
                    .eventType(eventType)
                    .correlationId(correlationId)
                    .payload(objectMapper.valueToTree(payload))
                    .occurredAt(OffsetDateTime.now(ZoneOffset.UTC))
                    .attempts(0)
                    .build());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Cannot serialize registration event", e);
        }
    }

    @Override
    public OrderMetricsResponse metrics(UUID eventId) {
        OrderMetricsProjection metric = registrations.metricsProjection(eventId);
        long confirmed = metric.getConfirmedCount();
        BigDecimal amount = money(metric.getCompletedAmount());
        BigDecimal average = confirmed == 0
                ? BigDecimal.ZERO
                : amount.divide(BigDecimal.valueOf(confirmed), 2, java.math.RoundingMode.HALF_UP);
        double completion = metric.getRegistrationCount() == 0
                ? 0
                : Math.round(confirmed * 10000.0 / metric.getRegistrationCount()) / 100.0;
        return new OrderMetricsResponse(
                eventId,
                "Order",
                metric.getRegistrationCount(),
                metric.getAttendeeCount(),
                confirmed,
                metric.getPendingCount(),
                metric.getCancelledCount(),
                metric.getRefundedCount(),
                metric.getTicketQuantity(),
                amount,
                average,
                completion);
    }

    @Override
    public List<OrderRegistrationReportRowResponse> reportRegistrations(UUID eventId) {
        return byEvent(eventId).stream().map(r -> new OrderRegistrationReportRowResponse(
                uuid(r.get("id")),
                uuid(r.get("attendee_id")),
                text(r, "attendee_name"),
                text(r, "attendee_email"),
                text(r, "status"),
                money(r.get("total_amount")),
                money(r.get("final_amount")),
                instant(r.get("created_at")))).toList();
    }

    @Override
    public List<OrderItemReportRowResponse> reportItems(UUID eventId) {
        return registrations.itemReportProjection(eventId).stream()
                .map(row -> new OrderItemReportRowResponse(
                        row.getTicketTypeId(), row.getQuantity(), row.getUnitPrice(), row.getAmount()))
                .toList();
    }

    @Override
    public void checkpoint(String key, long source, long destination, String status) {
        checkpoints.upsert(key, source, destination, status);
    }

    private Map<String, Object> registrationMap(Registration r) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("id", r.getId());
        values.put("event_id", r.getEventId());
        values.put("attendee_id", r.getAttendeeId());
        values.put("attendee_name", r.getAttendeeName());
        values.put("attendee_email", r.getAttendeeEmail());
        values.put("status", r.getStatus());
        values.put("total_amount", r.getTotalAmount());
        values.put("discount_amount", r.getDiscountAmount());
        values.put("final_amount", r.getFinalAmount());
        values.put("coupon_code", r.getCouponCode());
        values.put("notes", r.getNotes());
        values.put("created_at", r.getCreatedAt());
        values.put("updated_at", r.getUpdatedAt());
        values.put("confirmed_at", r.getConfirmedAt());
        values.put("cancelled_at", r.getCancelledAt());
        return values;
    }

    private Map<String, Object> idempotencyMap(OrderIdempotency i) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("attendee_id", i.getAttendeeId());
        values.put("idempotency_key", i.getIdempotencyKey());
        values.put("request_hash", i.getRequestHash());
        values.put("registration_id", i.getRegistrationId());
        values.put("status", i.getStatus());
        values.put("created_at", i.getCreatedAt());
        values.put("updated_at", i.getUpdatedAt());
        return values;
    }

    private static boolean isConstraint(DataIntegrityViolationException e, String expected) {
        Throwable x = e.getMostSpecificCause();
        try {
            Object server = x.getClass().getMethod("getServerErrorMessage").invoke(x);
            if (server != null) {
                Object constraint = server.getClass().getMethod("getConstraint").invoke(server);
                if (expected.equals(String.valueOf(constraint))) return true;
            }
        } catch (Exception ignored) {
        }
        return String.valueOf(x.getMessage()).contains(expected);
    }

    private static UUID uuid(Object value) {
        return value instanceof UUID id ? id : UUID.fromString(String.valueOf(value));
    }

    private static BigDecimal money(Object value) {
        return value == null ? BigDecimal.ZERO
                : value instanceof BigDecimal b ? b : new BigDecimal(String.valueOf(value));
    }

    private static String text(Map<String, Object> values, String key) {
        return values.get(key) == null ? null : String.valueOf(values.get(key));
    }

    private static Instant instant(Object value) {
        return value instanceof Instant i ? i
                : value instanceof OffsetDateTime o ? o.toInstant() : null;
    }
}
