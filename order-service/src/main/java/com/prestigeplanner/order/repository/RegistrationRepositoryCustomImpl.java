package com.prestigeplanner.order.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;
import com.prestigeplanner.order.exception.DuplicateRegistrationException;
import com.prestigeplanner.order.exception.IdempotencyClaimLostException;
import com.prestigeplanner.order.validation.CanonicalTicketLines;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

@Service
@ConditionalOnProperty(name = "prestigeplanner.order.persistence-enabled", havingValue = "true")
@Transactional
public class RegistrationRepositoryCustomImpl implements RegistrationRepositoryCustom {
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public RegistrationRepositoryCustomImpl(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public UUID insert(
            UUID eventId,
            UUID attendeeId,
            RegisterEventRequest r,
            BigDecimal total,
            String status) {
        return insert(eventId, attendeeId, null, null, r, total, status, null);
    }

    public UUID insert(
            UUID eventId,
            UUID attendeeId,
            String name,
            String email,
            RegisterEventRequest r,
            BigDecimal total,
            String status,
            TicketQuoteResponse quote) {
        return insertRegistration(eventId, attendeeId, name, email, r, total, status, quote);
    }

    public UUID insertWithIdempotency(
            UUID eventId,
            UUID attendeeId,
            String name,
            String email,
            RegisterEventRequest r,
            BigDecimal total,
            TicketQuoteResponse quote,
            String key,
            String hash) {
        int claimed =
                jdbc.update(
                        "INSERT INTO"
                            + " order_idempotency(attendee_id,idempotency_key,request_hash,status)"
                            + " VALUES(?,?,?,'IN_PROGRESS') ON"
                            + " CONFLICT(attendee_id,idempotency_key) DO NOTHING",
                        attendeeId,
                        key,
                        hash);
        if (claimed != 1) throw new IdempotencyClaimLostException();
        UUID id = insertRegistration(eventId, attendeeId, name, email, r, total, "PENDING", quote);
        jdbc.update(
                "UPDATE order_idempotency SET registration_id=?,updated_at=now() WHERE"
                        + " attendee_id=? AND idempotency_key=?",
                id,
                attendeeId,
                key);
        return id;
    }

    private UUID insertRegistration(
            UUID eventId,
            UUID attendeeId,
            String name,
            String email,
            RegisterEventRequest r,
            BigDecimal total,
            String status,
            TicketQuoteResponse quote) {
        UUID id = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        Map<UUID, BigDecimal> prices =
                quote == null || quote.getTickets() == null
                        ? Map.of()
                        : quote.getTickets().stream()
                                .collect(
                                        java.util.stream.Collectors.toMap(
                                                TicketQuoteLineResponse::getTicketTypeId,
                                                TicketQuoteLineResponse::getPrice,
                                                (a, b) -> a));
        try {
            jdbc.update(
                    "INSERT INTO"
                        + " registrations(id,event_id,attendee_id,attendee_name,attendee_email,status,total_amount,discount_amount,final_amount,coupon_code,notes,created_at,updated_at,confirmed_at)"
                        + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    id,
                    eventId,
                    attendeeId,
                    name,
                    email,
                    status,
                    total,
                    BigDecimal.ZERO,
                    total,
                    r.getCouponCode(),
                    r.getNotes(),
                    now,
                    now,
                    null);
        } catch (DataIntegrityViolationException e) {
            if (isConstraint(e, "uq_registration_event_attendee"))
                throw new DuplicateRegistrationException(e);
            throw e;
        }
        for (TicketSelectionRequest s : CanonicalTicketLines.normalize(r.getTickets()))
            jdbc.update(
                    "INSERT INTO"
                        + " registration_items(id,registration_id,ticket_type_id,quantity,unit_price)"
                        + " VALUES(?,?,?,?,?)",
                    UUID.randomUUID(),
                    id,
                    s.getTicketTypeId(),
                    s.getQuantity(),
                    prices.getOrDefault(s.getTicketTypeId(), BigDecimal.ZERO));
        return id;
    }

    public Map<String, Object> registration(UUID id) {
        return jdbc.queryForMap("SELECT * FROM registrations WHERE id=?", id);
    }

    public Map<String, Object> registration(UUID eventId, UUID attendeeId) {
        try {
            return jdbc.queryForMap(
                    "SELECT * FROM registrations WHERE event_id=? AND attendee_id=?",
                    eventId,
                    attendeeId);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    public List<Map<String, Object>> byAttendee(UUID id) {
        return jdbc.queryForList(
                "SELECT * FROM registrations WHERE attendee_id=? ORDER BY created_at DESC", id);
    }

    public List<Map<String, Object>> byEvent(UUID id) {
        return jdbc.queryForList(
                "SELECT * FROM registrations WHERE event_id=? ORDER BY created_at DESC", id);
    }

    public Map<String, Object> idempotency(UUID attendeeId, String key) {
        try {
            return jdbc.queryForMap(
                    "SELECT * FROM order_idempotency WHERE attendee_id=? AND idempotency_key=?",
                    attendeeId,
                    key);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    public void markIdempotency(UUID attendeeId, String key, String status) {
        if (key != null)
            jdbc.update(
                    "UPDATE order_idempotency SET status=?,updated_at=now() WHERE attendee_id=? AND"
                            + " idempotency_key=?",
                    status,
                    attendeeId,
                    key);
    }

    public String storedOrderHash(Map<String, Object> r) {
        return CanonicalTicketLines.orderHash(
                (UUID) r.get("attendee_id"),
                (UUID) r.get("event_id"),
                items((UUID) r.get("id")),
                (String) r.get("coupon_code"),
                (String) r.get("notes"));
    }

    public List<TicketSelectionRequest> items(UUID registrationId) {
        return jdbc
                .queryForList(
                        "SELECT ticket_type_id,quantity FROM registration_items WHERE"
                                + " registration_id=? ORDER BY ticket_type_id",
                        registrationId)
                .stream()
                .map(
                        m ->
                                new TicketSelectionRequest(
                                        (UUID) m.get("ticket_type_id"),
                                        ((Number) m.get("quantity")).intValue()))
                .toList();
    }

    public int confirm(UUID id) {
        Timestamp now = Timestamp.from(Instant.now());
        return jdbc.update(
                "UPDATE registrations SET status='CONFIRMED',confirmed_at=?,updated_at=? WHERE id=?"
                        + " AND status='PENDING'",
                now,
                now,
                id);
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
            jdbc.update(
                    """
                    INSERT INTO outbox_event(event_id,topic,event_key,event_type,correlation_id,traceparent,payload,occurred_at)
                    VALUES (?,?,?,?,?,NULL,?::jsonb,now())
                    ON CONFLICT (event_id) DO NOTHING
                    """,
                    eventId,
                    topic,
                    aggregateId.toString(),
                    eventType,
                    correlationId,
                    objectMapper.writeValueAsString(payload));
        } catch (Exception ex) {
            throw new IllegalStateException("Cannot serialize registration event", ex);
        }
    }

    public OrderMetricsResponse metrics(UUID eventId) {
        Map<String, Object> m =
                jdbc.queryForMap(
                        "WITH event_regs AS (SELECT * FROM registrations WHERE"
                            + " event_id=?),registration_stats AS (SELECT count(*)"
                            + " registration_count,count(DISTINCT attendee_id)"
                            + " attendee_count,count(*) FILTER(WHERE status='CONFIRMED')"
                            + " confirmed_count,count(*) FILTER(WHERE status='PENDING')"
                            + " pending_count,count(*) FILTER(WHERE status='CANCELLED')"
                            + " cancelled_count,count(*) FILTER(WHERE status='REFUNDED')"
                            + " refunded_count,coalesce(sum(final_amount) FILTER(WHERE"
                            + " status='CONFIRMED'),0) completed_amount FROM event_regs),item_stats"
                            + " AS (SELECT coalesce(sum(i.quantity),0) ticket_quantity FROM"
                            + " registration_items i JOIN event_regs r ON r.id=i.registration_id)"
                            + " SELECT rs.*,isx.ticket_quantity FROM registration_stats rs CROSS"
                            + " JOIN item_stats isx",
                        eventId);
        long registrations = num(m, "registration_count"), confirmed = num(m, "confirmed_count");
        BigDecimal amount = money(m.get("completed_amount"));
        BigDecimal average =
                confirmed == 0
                        ? BigDecimal.ZERO
                        : amount.divide(
                                BigDecimal.valueOf(confirmed), 2, java.math.RoundingMode.HALF_UP);
        double completion =
                registrations == 0 ? 0 : Math.round(confirmed * 10000.0 / registrations) / 100.0;
        return new OrderMetricsResponse(
                eventId,
                "Order",
                registrations,
                num(m, "attendee_count"),
                confirmed,
                num(m, "pending_count"),
                num(m, "cancelled_count"),
                num(m, "refunded_count"),
                num(m, "ticket_quantity"),
                amount,
                average,
                completion);
    }

    public List<OrderRegistrationReportRowResponse> reportRegistrations(UUID eventId) {
        return byEvent(eventId).stream()
                .map(
                        r ->
                                new OrderRegistrationReportRowResponse(
                                        (UUID) r.get("id"),
                                        (UUID) r.get("attendee_id"),
                                        text(r, "attendee_name"),
                                        text(r, "attendee_email"),
                                        text(r, "status"),
                                        money(r.get("total_amount")),
                                        money(r.get("final_amount")),
                                        instant(r.get("created_at"))))
                .toList();
    }

    public List<OrderItemReportRowResponse> reportItems(UUID eventId) {
        return jdbc
                .queryForList(
                        "SELECT i.ticket_type_id,coalesce(sum(i.quantity),0)"
                            + " quantity,coalesce(sum(i.quantity*i.unit_price),0)"
                            + " amount,min(i.unit_price) unit_price FROM registration_items i JOIN"
                            + " registrations r ON r.id=i.registration_id WHERE r.event_id=? GROUP"
                            + " BY i.ticket_type_id ORDER BY i.ticket_type_id",
                        eventId)
                .stream()
                .map(
                        r ->
                                new OrderItemReportRowResponse(
                                        (UUID) r.get("ticket_type_id"),
                                        num(r, "quantity"),
                                        money(r.get("unit_price")),
                                        money(r.get("amount"))))
                .toList();
    }

    public void checkpoint(String key, long source, long destination, String status) {
        jdbc.update(
                "INSERT INTO"
                    + " migration_checkpoint(checkpoint_key,source_count,destination_count,status)"
                    + " VALUES(?,?,?,?) ON CONFLICT(checkpoint_key) DO UPDATE SET"
                    + " source_count=excluded.source_count,destination_count=excluded.destination_count,status=excluded.status,captured_at=now()",
                key,
                source,
                destination,
                status);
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

    private static long num(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v == null ? 0 : ((Number) v).longValue();
    }

    private static BigDecimal money(Object v) {
        return v == null
                ? BigDecimal.ZERO
                : (v instanceof BigDecimal b ? b : new BigDecimal(String.valueOf(v)));
    }

    private static String text(Map<String, Object> m, String k) {
        return m.get(k) == null ? null : String.valueOf(m.get(k));
    }

    private static Instant instant(Object v) {
        if (v instanceof Timestamp t) return t.toInstant();
        if (v instanceof Instant i) return i;
        return null;
    }
}
