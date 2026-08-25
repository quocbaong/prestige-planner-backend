package com.prestigeplanner.ticket.repository;

import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;
import com.prestigeplanner.ticket.validation.CanonicalTicketLines;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

@Service
@ConditionalOnProperty(name = "prestigeplanner.ticket.persistence-enabled", havingValue = "true")
@Transactional
public class TicketRepositoryCustomImpl implements TicketRepositoryCustom {
    private static final Logger log = LoggerFactory.getLogger(TicketRepository.class);
    private final JdbcTemplate jdbc;

    public TicketRepositoryCustomImpl(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Map<String, Object>> types(UUID e) {
        return jdbc.queryForList(
                "SELECT * FROM ticket_types WHERE event_id=? ORDER BY created_at", e);
    }

    public Map<String, Object> type(UUID id) {
        try {
            return jdbc.queryForMap("SELECT * FROM ticket_types WHERE id=?", id);
        } catch (EmptyResultDataAccessException e) {
            throw nf("Ticket type not found: " + id);
        }
    }

    public UUID insertType(UUID e, CreateTicketTypeRequest r) {
        validateCreateType(r);
        UUID id = UUID.randomUUID();
        Timestamp n = ts(Instant.now());
        jdbc.update(
                "INSERT INTO"
                    + " ticket_types(id,event_id,name,description,price,total_quantity,max_per_order,sale_start_date,sale_end_date,created_at,updated_at)"
                    + " VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                id,
                e,
                r.getName(),
                r.getDescription(),
                nz(r.getPrice()),
                r.getTotalQuantity(),
                r.getMaxPerOrder() == null ? 10 : r.getMaxPerOrder(),
                ts(r.getSaleStartDate()),
                ts(r.getSaleEndDate()),
                n,
                n);
        return id;
    }

    public void updateType(UUID id, UpdateTicketTypeRequest r) {
        Map<String, Object> o = type(id);
        Object name = v(r.getName(), o, "name"),
                desc = v(r.getDescription(), o, "description"),
                price = v(r.getPrice(), o, "price"),
                total = v(r.getTotalQuantity(), o, "total_quantity"),
                max = v(r.getMaxPerOrder(), o, "max_per_order"),
                start =
                        r.getSaleStartDate() != null
                                ? ts(r.getSaleStartDate())
                                : o.get("sale_start_date"),
                end = r.getSaleEndDate() != null ? ts(r.getSaleEndDate()) : o.get("sale_end_date"),
                active = r.getIsActive() != null ? r.getIsActive() : o.get("is_active");
        validateTypeValues(
                String.valueOf(name),
                (BigDecimal) price,
                ((Number) total).intValue(),
                ((Number) max).intValue(),
                start,
                end);
        int sold = integer(o, "sold_quantity");
        if (((Number) total).intValue() < sold)
            throw conflict("Cannot reduce total quantity below sold quantity (" + sold + ")");
        jdbc.update(
                "UPDATE ticket_types SET"
                    + " name=?,description=?,price=?,total_quantity=?,max_per_order=?,sale_start_date=?,sale_end_date=?,is_active=?,updated_at=?"
                    + " WHERE id=?",
                name,
                desc,
                price,
                total,
                max,
                start,
                end,
                active,
                ts(Instant.now()),
                id);
    }

    public void deleteType(UUID id) {
        if (jdbc.queryForObject(
                        "SELECT count(*) FROM tickets WHERE ticket_type_id=?", Long.class, id)
                > 0) throw conflict("Ticket type has issued tickets");
        jdbc.update("DELETE FROM ticket_types WHERE id=?", id);
    }

    public TicketTypeResponse response(Map<String, Object> m) {
        return new TicketTypeResponse(
                uuid(m, "id"),
                uuid(m, "event_id"),
                str(m, "name"),
                str(m, "description"),
                dec(m, "price"),
                integer(m, "total_quantity"),
                integer(m, "sold_quantity"),
                integer(m, "max_per_order"),
                instant(m, "sale_start_date"),
                instant(m, "sale_end_date"),
                bool(m, "is_active"),
                instant(m, "created_at"),
                instant(m, "updated_at"));
    }

    public TicketQuoteResponse quote(TicketQuoteRequest r) {
        List<TicketLineRequest> ls = norm(r == null ? null : r.getTickets());
        if (r.getEventId() == null) throw bad("eventId must not be null");
        List<TicketQuoteLineResponse> out = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (TicketLineRequest l : ls) {
            Map<String, Object> t = type(l.getTicketTypeId());
            belongs(t, r.getEventId());
            saleable(t);
            int av = integer(t, "total_quantity") - integer(t, "sold_quantity");
            if (l.getQuantity() > av) throw conflict("Not enough tickets available");
            if (l.getQuantity() > integer(t, "max_per_order"))
                throw conflict("Maximum tickets per order");
            BigDecimal p = dec(t, "price");
            out.add(
                    new TicketQuoteLineResponse(
                            uuid(t, "id"),
                            str(t, "name"),
                            p,
                            integer(t, "max_per_order"),
                            av,
                            true));
            total = total.add(p.multiply(BigDecimal.valueOf(l.getQuantity())));
        }
        return new TicketQuoteResponse(r.getEventId(), out, total);
    }

    public List<TicketItemResponse> issue(IssueTicketRequest r) {
        if (r == null || r.getRegistrationId() == null || r.getEventId() == null)
            throw bad("registrationId and eventId must not be null");
        return issueInternal(
                r.getRegistrationId(),
                r.getEventId(),
                r.getTickets(),
                r.getHolderName(),
                r.getHolderEmail(),
                r.getHolderPhone(),
                false);
    }

    public List<TicketItemResponse> repairIssue(RepairIssueRequest r) {
        if (r == null || r.getRegistrationId() == null || r.getEventId() == null)
            throw bad("registrationId and eventId must not be null");
        return issueInternal(
                r.getRegistrationId(),
                r.getEventId(),
                r.getTickets(),
                r.getHolderName(),
                r.getHolderEmail(),
                r.getHolderPhone(),
                true);
    }

    private List<TicketItemResponse> issueInternal(
            UUID registrationId,
            UUID eventId,
            List<TicketLineRequest> raw,
            String holderName,
            String holderEmail,
            String holderPhone,
            boolean repair) {
        List<TicketLineRequest> want = norm(raw);
        String hash = CanonicalTicketLines.issuanceHash(registrationId, eventId, want);
        Map<String, Object> stored = issuance(registrationId);
        List<Map<String, Object>> actualRows = rawTickets(registrationId);
        boolean actualEmpty = actualRows.isEmpty();
        boolean actualMatch = matches(actualRows, want);
        if (actualMatch) {
            if (stored == null)
                jdbc.update(
                        "INSERT INTO ticket_issuance(registration_id,event_id,request_hash)"
                                + " VALUES(?,?,?) ON CONFLICT(registration_id) DO NOTHING",
                        registrationId,
                        eventId,
                        hash);
            else if (!hash.equals(String.valueOf(stored.get("request_hash")))) {
                jdbc.update(
                        "UPDATE ticket_issuance SET request_hash=?,event_id=? WHERE"
                                + " registration_id=?",
                        hash,
                        eventId,
                        registrationId);
                log.info(
                        "code=LEGACY_ISSUANCE_HASH_REWRITTEN registrationId={} eventId={}",
                        registrationId,
                        eventId);
            }
            return tickets(registrationId);
        }
        if (!actualEmpty || stored != null) throw review();
        if (repair) validateRepair(eventId, want);
        else validateIssuance(eventId, want);
        int claimed =
                jdbc.update(
                        "INSERT INTO ticket_issuance(registration_id,event_id,request_hash)"
                                + " VALUES(?,?,?) ON CONFLICT(registration_id) DO NOTHING",
                        registrationId,
                        eventId,
                        hash);
        if (claimed != 1) throw review();
        Timestamp n = ts(Instant.now());
        for (TicketLineRequest l : want)
            for (int i = 0; i < l.getQuantity(); i++) {
                UUID id = UUID.randomUUID();
                String code =
                        "TKT-"
                                + UUID.randomUUID()
                                        .toString()
                                        .replace("-", "")
                                        .substring(0, 8)
                                        .toUpperCase(Locale.ROOT);
                jdbc.update(
                        "INSERT INTO"
                            + " tickets(id,registration_id,event_id,ticket_type_id,ticket_code,status,holder_name,holder_email,holder_phone,created_at,updated_at)"
                            + " VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                        id,
                        registrationId,
                        eventId,
                        l.getTicketTypeId(),
                        code,
                        "ACTIVE",
                        holderName,
                        holderEmail,
                        holderPhone,
                        n,
                        n);
            }
        return tickets(registrationId);
    }

    private Map<String, Object> issuance(UUID id) {
        try {
            return jdbc.queryForMap("SELECT * FROM ticket_issuance WHERE registration_id=?", id);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    private List<Map<String, Object>> rawTickets(UUID id) {
        return jdbc.queryForList(
                "SELECT * FROM tickets WHERE registration_id=? ORDER BY ticket_type_id,created_at",
                id);
    }

    private boolean matches(List<Map<String, Object>> rows, List<TicketLineRequest> want) {
        Map<UUID, Integer> actual = new HashMap<>();
        for (Map<String, Object> row : rows)
            actual.merge(uuid(row, "ticket_type_id"), 1, Integer::sum);
        Map<UUID, Integer> expected = new HashMap<>();
        for (TicketLineRequest l : want) expected.put(l.getTicketTypeId(), l.getQuantity());
        return actual.equals(expected);
    }

    private ResponseStatusException review() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "TICKET_ISSUANCE_PAYLOAD_MISMATCH");
    }

    public List<PendingQrTicketResponse> pendingQrTickets(UUID id) {
        return jdbc.query(
                "SELECT t.id,t.event_id,t.ticket_code FROM tickets t WHERE t.registration_id=? AND"
                        + " NOT EXISTS(SELECT 1 FROM qr_codes q WHERE q.ticket_id=t.id) ORDER BY"
                        + " t.ticket_type_id,t.created_at",
                (rs, n) ->
                        new PendingQrTicketResponse(
                                rs.getObject("id", UUID.class),
                                rs.getObject("event_id", UUID.class),
                                rs.getString("ticket_code")),
                id);
    }

    public @Transactional List<TicketItemResponse> persistConfirmation(
            UUID id, List<StaticQrArtifactResponse> artifacts) {
        List<Map<String, Object>> p =
                jdbc.queryForList(
                        "SELECT t.* FROM tickets t WHERE t.registration_id=? AND NOT EXISTS(SELECT"
                                + " 1 FROM qr_codes q WHERE q.ticket_id=t.id) ORDER BY"
                                + " t.ticket_type_id,t.created_at FOR UPDATE",
                        id);
        if (p.isEmpty()) return tickets(id);
        Map<UUID, StaticQrArtifactResponse> byId =
                artifacts.stream()
                        .collect(
                                java.util.stream.Collectors.toMap(
                                        StaticQrArtifactResponse::getTicketId, x -> x));
        Map<UUID, Integer> counts = new HashMap<>();
        for (Map<String, Object> t : p) counts.merge(uuid(t, "ticket_type_id"), 1, Integer::sum);
        for (Map.Entry<UUID, Integer> e : counts.entrySet()) {
            int u =
                    jdbc.update(
                            "UPDATE ticket_types SET sold_quantity=sold_quantity+?,updated_at=now()"
                                    + " WHERE id=? AND sold_quantity+? <= total_quantity",
                            e.getValue(),
                            e.getKey(),
                            e.getValue());
            if (u != 1)
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "FULFILLMENT_CAPACITY_CONFLICT");
        }
        for (Map<String, Object> t : p) {
            UUID tid = uuid(t, "id");
            StaticQrArtifactResponse qr = byId.get(tid);
            if (qr == null) throw bad("Missing QR artifact for ticket " + tid);
            jdbc.update(
                    "INSERT INTO qr_codes(id,ticket_id,token,image_url,created_at,updated_at)"
                            + " VALUES(?,?,?, ?,now(),now())",
                    UUID.randomUUID(),
                    tid,
                    qr.getToken(),
                    qr.getImageUrl());
            jdbc.update("UPDATE tickets SET updated_at=now() WHERE id=?", tid);
        }
        return tickets(id);
    }

    public List<TicketItemResponse> tickets(UUID id) {
        return jdbc
                .queryForList(
                        "SELECT t.*,tt.name ticket_type_name,tt.price ticket_price,q.token"
                            + " qr_token,q.image_url qr_image_url FROM tickets t JOIN ticket_types"
                            + " tt ON tt.id=t.ticket_type_id LEFT JOIN qr_codes q ON"
                            + " q.ticket_id=t.id WHERE t.registration_id=? ORDER BY"
                            + " t.ticket_type_id,t.created_at",
                        id)
                .stream()
                .map(this::item)
                .toList();
    }

    public FulfillmentStateResponse fulfillment(FulfillmentStateRequest r) {
        List<TicketLineRequest> want = norm(r.getTickets());
        List<Map<String, Object>> rows = rawTickets(r.getRegistrationId());
        return new FulfillmentStateResponse(
                matches(rows, want),
                !rows.isEmpty()
                        && jdbc.queryForObject(
                                        "SELECT count(*) FROM tickets t WHERE t.registration_id=?"
                                                + " AND NOT EXISTS(SELECT 1 FROM qr_codes q WHERE"
                                                + " q.ticket_id=t.id)",
                                        Long.class,
                                        r.getRegistrationId())
                                == 0,
                tickets(r.getRegistrationId()));
    }

    public TicketItemResponse checkin(CheckInRequest r, UUID by) {
        if (by == null)
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "Authenticated organizer is required");
        if (r == null
                || r.getEventId() == null
                || (blank(r.getToken()) && blank(r.getTicketCode())))
            throw bad("eventId and token or ticketCode are required");
        String tok = blank(r.getToken()) ? null : r.getToken(),
                code = blank(r.getTicketCode()) ? null : r.getTicketCode();
        Map<String, Object> cand = byEvent(r.getEventId(), tok, code);
        if (cand == null) throw nf("Ticket does not belong to event or ticket not found");
        UUID id = uuid(cand, "id");
        Map<String, Object> updated;
        try {
            updated =
                    jdbc.queryForMap(
                            "UPDATE tickets SET"
                                + " status='USED',checked_in_at=now(),checked_in_by=?,updated_at=now()"
                                + " WHERE id=? AND event_id=? AND status='ACTIVE' RETURNING *",
                            by,
                            id,
                            r.getEventId());
        } catch (EmptyResultDataAccessException e) {
            Map<String, Object> current =
                    jdbc.queryForMap("SELECT status FROM tickets WHERE id=?", id);
            if (!"ACTIVE".equals(str(current, "status"))) throw conflict("Ticket is not active");
            throw nf("Ticket QR not found");
        }
        Map<String, Object> out =
                jdbc.queryForMap(
                        "SELECT t.*,tt.name ticket_type_name,tt.price ticket_price,q.token"
                            + " qr_token,q.image_url qr_image_url FROM tickets t JOIN ticket_types"
                            + " tt ON tt.id=t.ticket_type_id JOIN qr_codes q ON q.ticket_id=t.id"
                            + " WHERE t.id=?",
                        id);
        out.put("status", updated.get("status"));
        out.put("checked_in_at", updated.get("checked_in_at"));
        out.put("checked_in_by", updated.get("checked_in_by"));
        return item(out);
    }

    public TicketMetricResponse metrics(UUID e) {
        Map<String, Object> m =
                jdbc.queryForMap(
                        "WITH params AS (SELECT ?::uuid AS event_id),tc AS (SELECT count(*)"
                            + " FILTER(WHERE t.status='ACTIVE' AND q.ticket_id IS NOT NULL)"
                            + " active,count(*) FILTER(WHERE t.status='USED') checked,count(*)"
                            + " FILTER(WHERE t.status='CANCELLED') cancelled FROM tickets t LEFT"
                            + " JOIN qr_codes q ON q.ticket_id=t.id,params p WHERE"
                            + " t.event_id=p.event_id),ty AS (SELECT"
                            + " coalesce(sum(tt.total_quantity),0)"
                            + " total_capacity,coalesce(sum(tt.sold_quantity),0) type_sold,count(*)"
                            + " ticket_type_count FROM ticket_types tt,params p WHERE"
                            + " tt.event_id=p.event_id),qc AS (SELECT count(*) qr_issued FROM"
                            + " qr_codes q JOIN tickets t ON t.id=q.ticket_id,params p WHERE"
                            + " t.event_id=p.event_id) SELECT"
                            + " tc.active,tc.checked,tc.cancelled,ty.total_capacity,ty.type_sold,ty.ticket_type_count,qc.qr_issued"
                            + " FROM tc CROSS JOIN ty CROSS JOIN qc",
                        e);
        long sold = num(m, "type_sold"),
                checked = num(m, "checked"),
                cap = num(m, "total_capacity");
        return new TicketMetricResponse(
                e,
                sold,
                num(m, "active"),
                checked,
                num(m, "cancelled"),
                sold == 0 ? 0 : Math.round(checked * 10000.0 / sold) / 100.0,
                cap,
                Math.max(0, cap - sold),
                num(m, "qr_issued"),
                num(m, "ticket_type_count"));
    }

    public List<TicketItemResponse> ticketsByEvent(UUID e) {
        return jdbc
                .queryForList(
                        "SELECT t.*,tt.name ticket_type_name,tt.price ticket_price,q.token"
                            + " qr_token,q.image_url qr_image_url FROM tickets t JOIN ticket_types"
                            + " tt ON tt.id=t.ticket_type_id LEFT JOIN qr_codes q ON"
                            + " q.ticket_id=t.id WHERE t.event_id=? ORDER BY t.created_at",
                        e)
                .stream()
                .map(this::item)
                .toList();
    }

    private void validateIssuance(UUID e, List<TicketLineRequest> ls) {
        for (TicketLineRequest l : ls) {
            Map<String, Object> t = type(l.getTicketTypeId());
            belongs(t, e);
            saleable(t);
            int av = integer(t, "total_quantity") - integer(t, "sold_quantity");
            if (l.getQuantity() > av)
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "FULFILLMENT_CAPACITY_CONFLICT");
            if (l.getQuantity() > integer(t, "max_per_order"))
                throw conflict("Maximum tickets per order");
        }
    }

    private void validateRepair(UUID e, List<TicketLineRequest> ls) {
        for (TicketLineRequest l : ls) {
            Map<String, Object> t = type(l.getTicketTypeId());
            belongs(t, e);
            int av = integer(t, "total_quantity") - integer(t, "sold_quantity");
            if (l.getQuantity() > av)
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "FULFILLMENT_CAPACITY_CONFLICT");
        }
    }

    private void belongs(Map<String, Object> t, UUID e) {
        if (!e.equals(uuid(t, "event_id"))) throw bad("Ticket type does not belong to event");
    }

    private void saleable(Map<String, Object> t) {
        Instant n = Instant.now(),
                s = instant(t, "sale_start_date"),
                end = instant(t, "sale_end_date");
        if (!Boolean.TRUE.equals(bool(t, "is_active"))
                || (s != null && n.isBefore(s))
                || (end != null && !n.isBefore(end)))
            throw conflict("Ticket type is not available");
    }

    private List<TicketLineRequest> norm(List<TicketLineRequest> ls) {
        try {
            return CanonicalTicketLines.normalize(ls);
        } catch (IllegalArgumentException e) {
            throw bad(e.getMessage());
        }
    }

    private void validateCreateType(CreateTicketTypeRequest r) {
        if (r == null) throw bad("Ticket type is required");
        validateTypeValues(
                r.getName(),
                nz(r.getPrice()),
                r.getTotalQuantity(),
                r.getMaxPerOrder() == null ? 10 : r.getMaxPerOrder(),
                ts(r.getSaleStartDate()),
                ts(r.getSaleEndDate()));
    }

    private void validateTypeValues(
            String name, BigDecimal price, Integer total, int max, Object s, Object e) {
        if (name == null || name.isBlank()) throw bad("Ticket type name is required");
        if (price == null || price.signum() < 0) throw bad("Ticket price must be non-negative");
        if (total == null || total < 0) throw bad("Ticket capacity must be non-negative");
        if (max < 0) throw bad("maxPerOrder must be non-negative");
        Instant start = toInstant(s), end = toInstant(e);
        if (start != null && end != null && !start.isBefore(end))
            throw bad("Sale start date must be before sale end date");
    }

    private Map<String, Object> byEvent(UUID e, String tok, String code) {
        List<Map<String, Object>> x =
                jdbc.queryForList(
                        "SELECT t.id,t.event_id,t.status FROM tickets t JOIN qr_codes q ON"
                            + " q.ticket_id=t.id WHERE t.event_id=? AND (q.token=CAST(? AS VARCHAR)"
                            + " OR t.ticket_code=CAST(? AS VARCHAR)) LIMIT 1",
                        e,
                        tok,
                        code);
        return x.isEmpty() ? null : x.get(0);
    }

    private TicketItemResponse item(Map<String, Object> m) {
        return new TicketItemResponse(
                uuid(m, "id"),
                str(m, "ticket_code"),
                str(m, "ticket_type_name"),
                dec(m, "ticket_price"),
                str(m, "status"),
                str(m, "qr_token"),
                str(m, "qr_image_url"),
                instant(m, "checked_in_at"));
    }

    private static Object v(Object x, Map<String, Object> m, String k) {
        return x == null ? m.get(k) : x;
    }

    private static boolean blank(String x) {
        return x == null || x.isBlank();
    }

    private static Timestamp ts(Instant x) {
        return x == null ? null : Timestamp.from(x);
    }

    private static Instant toInstant(Object x) {
        return x instanceof Timestamp t ? t.toInstant() : x instanceof Instant i ? i : null;
    }

    private static BigDecimal nz(BigDecimal x) {
        return x == null ? BigDecimal.ZERO : x;
    }

    private static UUID uuid(Map<String, Object> m, String k) {
        return (UUID) m.get(k);
    }

    private static String str(Map<String, Object> m, String k) {
        return m.get(k) == null ? null : String.valueOf(m.get(k));
    }

    private static Integer integer(Map<String, Object> m, String k) {
        return ((Number) m.get(k)).intValue();
    }

    private static long num(Map<String, Object> m, String k) {
        return ((Number) m.getOrDefault(k, 0)).longValue();
    }

    private static BigDecimal dec(Map<String, Object> m, String k) {
        return m.get(k) == null ? BigDecimal.ZERO : (BigDecimal) m.get(k);
    }

    private static Boolean bool(Map<String, Object> m, String k) {
        return (Boolean) m.get(k);
    }

    private static Instant instant(Map<String, Object> m, String k) {
        return toInstant(m.get(k));
    }

    private static ResponseStatusException bad(String x) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, x);
    }

    private static ResponseStatusException conflict(String x) {
        return new ResponseStatusException(HttpStatus.CONFLICT, x);
    }

    private static ResponseStatusException nf(String x) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, x);
    }
}
