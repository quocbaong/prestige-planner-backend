package com.prestigeplanner.ticket.repository;

import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;
import com.prestigeplanner.ticket.entity.Ticket;
import com.prestigeplanner.ticket.entity.TicketIssuance;
import com.prestigeplanner.ticket.entity.TicketType;
import com.prestigeplanner.ticket.exception.TicketConflictException;
import com.prestigeplanner.ticket.qr.StaticQrImageProvider;
import com.prestigeplanner.ticket.validation.CanonicalTicketLines;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@ConditionalOnProperty(name = "prestigeplanner.ticket.persistence-enabled", havingValue = "true")
@Transactional
public class TicketRepositoryCustomImpl implements TicketRepositoryCustom {
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;
    private final TicketRepository tickets;
    private final TicketTypeRepository typesRepository;
    private final TicketIssuanceRepository issuances;
    private final QrCodeRepository qrCodes;

    public TicketRepositoryCustomImpl(
            @org.springframework.context.annotation.Lazy TicketRepository tickets,
            TicketTypeRepository typesRepository,
            TicketIssuanceRepository issuances,
            QrCodeRepository qrCodes) {
        this.tickets = tickets;
        this.typesRepository = typesRepository;
        this.issuances = issuances;
        this.qrCodes = qrCodes;
    }

    @Override
    public List<Map<String, Object>> types(UUID eventId) {
        return typesRepository.findByEventIdOrderByCreatedAtAsc(eventId).stream()
                .map(this::typeMap).toList();
    }

    @Override
    public Map<String, Object> type(UUID id) {
        return typesRepository.findById(id).map(this::typeMap)
                .orElseThrow(() -> nf("Ticket type not found: " + id));
    }

    @Override
    public UUID insertType(UUID eventId, CreateTicketTypeRequest request) {
        validateCreateType(request);
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        typesRepository.save(TicketType.builder()
                .id(id).eventId(eventId).name(request.getName()).description(request.getDescription())
                .price(nz(request.getPrice())).totalQuantity(request.getTotalQuantity())
                .maxPerOrder(request.getMaxPerOrder() == null ? 10 : request.getMaxPerOrder())
                .saleStartDate(request.getSaleStartDate()).saleEndDate(request.getSaleEndDate())
                .active(true).createdAt(now).updatedAt(now).build());
        return id;
    }

    @Override
    public void updateType(UUID id, UpdateTicketTypeRequest request) {
        TicketType type = typesRepository.findByIdForUpdate(id)
                .orElseThrow(() -> nf("Ticket type not found: " + id));
        String name = value(request.getName(), type.getName());
        String description = value(request.getDescription(), type.getDescription());
        BigDecimal price = request.getPrice() == null ? type.getPrice() : request.getPrice();
        int total = request.getTotalQuantity() == null ? type.getTotalQuantity() : request.getTotalQuantity();
        int max = request.getMaxPerOrder() == null ? type.getMaxPerOrder() : request.getMaxPerOrder();
        Instant start = request.getSaleStartDate() == null ? type.getSaleStartDate() : request.getSaleStartDate();
        Instant end = request.getSaleEndDate() == null ? type.getSaleEndDate() : request.getSaleEndDate();
        boolean active = request.getIsActive() == null ? type.isActive() : request.getIsActive();
        validateTypeValues(name, price, total, max, start, end);
        if (total < type.getSoldQuantity()) {
            throw conflict("Cannot reduce total quantity below sold quantity (" + type.getSoldQuantity() + ")");
        }
        type.setName(name); type.setDescription(description); type.setPrice(price);
        type.setTotalQuantity(total); type.setMaxPerOrder(max); type.setSaleStartDate(start);
        type.setSaleEndDate(end); type.setActive(active); type.setUpdatedAt(Instant.now());
        typesRepository.save(type);
    }

    @Override
    public void deleteType(UUID id) {
        if (tickets.countByTicketTypeId(id) > 0) {
            throw conflict("Ticket type has issued tickets");
        }
        typesRepository.deleteById(id);
    }

    @Override
    public TicketTypeResponse response(Map<String, Object> map) {
        return new TicketTypeResponse(
                uuid(map, "id"), uuid(map, "event_id"), str(map, "name"), str(map, "description"),
                dec(map, "price"), integer(map, "total_quantity"), integer(map, "sold_quantity"),
                integer(map, "max_per_order"), instant(map, "sale_start_date"), instant(map, "sale_end_date"),
                bool(map, "is_active"), instant(map, "created_at"), instant(map, "updated_at"));
    }

    @Override
    public TicketQuoteResponse quote(TicketQuoteRequest request) {
        if (request == null || request.getEventId() == null) throw bad("eventId must not be null");
        List<TicketLineRequest> lines = norm(request.getTickets());
        List<TicketQuoteLineResponse> result = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (TicketLineRequest line : lines) {
            TicketType type = findType(line.getTicketTypeId());
            belongs(type, request.getEventId());
            saleable(type);
            int available = type.getTotalQuantity() - type.getSoldQuantity();
            if (line.getQuantity() > available)
                throw conflict("TICKETS_UNAVAILABLE", "Not enough tickets available");
            if (line.getQuantity() > type.getMaxPerOrder())
                throw conflict("MAX_PER_ORDER_EXCEEDED", "Maximum tickets per order");
            result.add(new TicketQuoteLineResponse(type.getId(), type.getName(), type.getPrice(),
                    type.getMaxPerOrder(), available, true));
            total = total.add(type.getPrice().multiply(BigDecimal.valueOf(line.getQuantity())));
        }
        return new TicketQuoteResponse(request.getEventId(), result, total);
    }

    @Override
    public List<TicketItemResponse> issue(IssueTicketRequest request) {
        if (request == null || request.getRegistrationId() == null || request.getEventId() == null)
            throw bad("registrationId and eventId must not be null");
        return issueInternal(request.getRegistrationId(), request.getEventId(), request.getTickets(),
                request.getHolderName(), request.getHolderEmail(), request.getHolderPhone(), request.getAttendeeId(), false);
    }

    @Override
    public List<TicketItemResponse> repairIssue(RepairIssueRequest request) {
        if (request == null || request.getRegistrationId() == null || request.getEventId() == null)
            throw bad("registrationId and eventId must not be null");
        return issueInternal(request.getRegistrationId(), request.getEventId(), request.getTickets(),
                request.getHolderName(), request.getHolderEmail(), request.getHolderPhone(), null, true);
    }

    private List<TicketItemResponse> issueInternal(UUID registrationId, UUID eventId,
            List<TicketLineRequest> raw, String holderName, String holderEmail, String holderPhone, UUID ownerId, boolean repair) {
        List<TicketLineRequest> wanted = norm(raw);
        boolean hasSeats = wanted.stream().anyMatch(l -> l.getSeatKeys() != null && !l.getSeatKeys().isEmpty());
        if (hasSeats) {
            lockEvent(eventId);
        }
        String hash = CanonicalTicketLines.issuanceHash(registrationId, eventId, wanted);
        TicketIssuance stored = issuances.findByRegistrationId(registrationId).orElse(null);
        List<Ticket> actual = tickets.findByRegistrationIdOrderByTicketTypeIdAscCreatedAtAsc(registrationId);
        if (matches(actual, wanted)) {
            if (stored == null) issuances.insertIfAbsent(registrationId, eventId, hash);
            else if (!hash.equals(stored.getRequestHash())) issuances.rewriteHash(registrationId, eventId, hash);
            return tickets(registrationId);
        }
        if (!actual.isEmpty() || stored != null) throw review();
        if (repair) validateRepair(eventId, wanted); else validateIssuance(eventId, wanted);
        if (hasSeats) {
            List<String> requestedSeats = wanted.stream()
                    .filter(l -> l.getSeatKeys() != null)
                    .flatMap(l -> l.getSeatKeys().stream())
                    .toList();
            List<Ticket> conflicts = tickets.findConflictingSeats(eventId, requestedSeats);
            if (!conflicts.isEmpty()) {
                List<String> conflictKeys = conflicts.stream().map(Ticket::getSeatKey).filter(Objects::nonNull).distinct().toList();
                List<String> conflictLabels = conflicts.stream()
                        .map(t -> t.getSeatLabel() != null && !t.getSeatLabel().isBlank() ? t.getSeatLabel() : t.getSeatKey())
                        .filter(Objects::nonNull).distinct().toList();
                Map<String, Object> fields = new LinkedHashMap<>();
                fields.put("seatKeys", conflictKeys);
                fields.put("seatLabels", conflictLabels);
                throw new TicketConflictException("SEAT_ALREADY_TAKEN",
                        "Ghế bạn chọn đã có người đặt trước: " + String.join(", ", conflictLabels), fields);
            }
        }
        if (issuances.insertIfAbsent(registrationId, eventId, hash) != 1) throw review();
        Instant now = Instant.now();
        for (TicketLineRequest line : wanted) {
            List<String> seats = line.getSeatKeys();
            Map<String, String> labels = line.getSeatLabels();
            for (int i = 0; i < line.getQuantity(); i++) {
                String seatKey = (seats != null && i < seats.size()) ? seats.get(i) : null;
                String seatLabel = seatKey != null
                        ? (labels != null && labels.get(seatKey) != null ? labels.get(seatKey) : seatKey)
                        : null;
                tickets.save(Ticket.builder().id(UUID.randomUUID()).registrationId(registrationId).eventId(eventId)
                        .ticketTypeId(line.getTicketTypeId())
                        .ticketCode("TKT-" + UUID.randomUUID().toString().replace("-", "")
                                .substring(0, 8).toUpperCase(Locale.ROOT))
                        .seatKey(seatKey).seatLabel(seatLabel)
                        .ownerId(ownerId).status("PENDING").holderName(holderName).holderEmail(holderEmail).holderPhone(holderPhone)
                        .createdAt(now).updatedAt(now).build());
            }
        }
        return tickets(registrationId);
    }

    @Override
    public List<PendingQrTicketResponse> pendingQrTickets(UUID registrationId) {
        return tickets.findPendingQr(registrationId).stream()
                .map(row -> new PendingQrTicketResponse(row.getTicketId(), row.getEventId(), row.getTicketCode()))
                .toList();
    }

    @Override
    public List<TicketItemResponse> persistConfirmation(UUID registrationId,
            List<StaticQrArtifactResponse> artifacts) {
        prepareConfirmation(registrationId, artifacts, null);
        return activate(registrationId);
    }

    @Override
    public List<TicketItemResponse> prepareConfirmation(UUID registrationId,
            List<StaticQrArtifactResponse> artifacts, Integer maxAttendees) {
        List<Ticket> all = tickets.findByRegistrationIdOrderByTicketTypeIdAscCreatedAtAsc(registrationId);
        if (all.isEmpty()) throw nf("Registration has no tickets");
        UUID eventId = all.get(0).getEventId();
        // Serialize checkout across ALL ticket types of the same event, on every service replica.
        entityManager.createNativeQuery("select pg_advisory_xact_lock(hashtextextended(cast(:eventId as text), 0))")
                .setParameter("eventId", eventId.toString()).getSingleResult();
        List<Ticket> pending = tickets.findPendingQrForUpdate(registrationId);
        if (pending.isEmpty()) return tickets(registrationId);
        if (maxAttendees != null) {
            long occupied = ((Number) entityManager.createNativeQuery(
                    "select coalesce(sum(sold_quantity), 0) from ticket_types where event_id = :eventId")
                    .setParameter("eventId", eventId).getSingleResult()).longValue();
            if (occupied + pending.size() > maxAttendees)
                throw conflict("ATTENDEE_LIMIT_EXCEEDED", "Event attendee capacity exceeded");
        }
        Map<UUID, StaticQrArtifactResponse> byId = artifacts.stream()
                .collect(Collectors.toMap(StaticQrArtifactResponse::getTicketId, Function.identity()));
        Map<UUID, Long> counts = pending.stream().collect(Collectors.groupingBy(Ticket::getTicketTypeId, Collectors.counting()));
        for (Map.Entry<UUID, Long> entry : new TreeMap<>(counts).entrySet()) {
            TicketType type = typesRepository.findByIdForUpdate(entry.getKey()).orElseThrow();
            saleable(type);
            long next = (long) type.getSoldQuantity() + entry.getValue();
            if (next > type.getTotalQuantity())
                throw conflict("FULFILLMENT_CAPACITY_CONFLICT", "Not enough tickets remain");
            type.setSoldQuantity((int) next); type.setUpdatedAt(Instant.now()); typesRepository.save(type);
        }
        for (Ticket ticket : pending) {
            StaticQrArtifactResponse artifact = byId.get(ticket.getId());
            if (artifact == null) throw bad("Missing QR artifact for ticket " + ticket.getId());
            qrCodes.insertIfAbsent(UUID.randomUUID(), ticket.getId(), artifact.getToken(), artifact.getImageUrl());
            ticket.setUpdatedAt(Instant.now()); tickets.save(ticket);
        }
        return tickets(registrationId);
    }

    @Override
    public List<TicketItemResponse> activate(UUID registrationId) {
        List<Ticket> all = tickets.findByRegistrationIdOrderByTicketTypeIdAscCreatedAtAsc(registrationId);
        if (all.isEmpty() || tickets.countPendingQr(registrationId) != 0)
            throw conflict("Tickets are not prepared for activation");
        UUID eventId = all.get(0).getEventId();
        lockEvent(eventId);
        all = tickets.findByRegistrationIdOrderByTicketTypeIdAscCreatedAtAsc(registrationId);
        if (all.stream().anyMatch(t -> !Set.of("PENDING", "ACTIVE", "USED").contains(t.getStatus())))
            throw conflict("Ticket is not activatable");
        entityManager.createQuery("update Ticket t set t.status = 'ACTIVE', t.updatedAt = :now where t.registrationId = :id and t.status = 'PENDING'")
                .setParameter("now", Instant.now()).setParameter("id", registrationId).executeUpdate();
        entityManager.flush();
        entityManager.clear();
        return tickets(registrationId);
    }

    @Override
    public List<TicketItemResponse> release(UUID registrationId) {
        List<Ticket> all = tickets.findByRegistrationIdOrderByTicketTypeIdAscCreatedAtAsc(registrationId);
        if (all.isEmpty()) return List.of();

        // Serialize with preparation and activation so an in-flight checkout cannot
        // recreate the reservation after it has been released.
        lockEvent(all.get(0).getEventId());
        List<Ticket> releasable = tickets.findReleasableForUpdate(registrationId);
        if (releasable.isEmpty()) return tickets(registrationId);

        Map<UUID, Long> preparedByType = new HashMap<>();
        for (Ticket ticket : releasable) {
            if (qrCodes.existsByTicketId(ticket.getId())) {
                preparedByType.merge(ticket.getTicketTypeId(), 1L, Long::sum);
                qrCodes.deleteByTicketId(ticket.getId());
            }
            ticket.setStatus("CANCELLED");
            ticket.setUpdatedAt(Instant.now());
        }
        for (Map.Entry<UUID, Long> entry : preparedByType.entrySet()) {
            TicketType type = typesRepository.findByIdForUpdate(entry.getKey()).orElseThrow();
            type.setSoldQuantity(Math.max(0, type.getSoldQuantity() - entry.getValue().intValue()));
            type.setUpdatedAt(Instant.now());
            typesRepository.save(type);
        }
        tickets.saveAll(releasable);
        entityManager.flush();
        entityManager.clear();
        return tickets(registrationId);
    }

    @Override
    public List<TicketItemResponse> tickets(UUID registrationId) {
        return tickets.findRowsByRegistrationId(registrationId).stream().map(this::item).toList();
    }

    @Override
    public FulfillmentStateResponse fulfillment(FulfillmentStateRequest request) {
        List<TicketLineRequest> wanted = norm(request.getTickets());
        List<Ticket> actual = tickets.findByRegistrationIdOrderByTicketTypeIdAscCreatedAtAsc(request.getRegistrationId());
        return new FulfillmentStateResponse(matches(actual, wanted),
                !actual.isEmpty() && tickets.countPendingQr(request.getRegistrationId()) == 0,
                tickets(request.getRegistrationId()));
    }

    @Override
    public TicketMetricResponse metrics(UUID eventId) {
        TicketMetricProjection metric = tickets.metricsProjection(eventId);
        long sold = metric.getTypeSold();
        return new TicketMetricResponse(eventId, sold, metric.getActive(), metric.getChecked(), metric.getCancelled(),
                sold == 0 ? 0 : Math.round(metric.getChecked() * 10000.0 / sold) / 100.0,
                metric.getTotalCapacity(), Math.max(0, metric.getTotalCapacity() - sold), metric.getQrIssued(),
                metric.getTicketTypeCount());
    }

    @Override
    public List<TicketReportRowResponse> ticketsByEvent(UUID eventId) {
        return tickets.findRowsByEventId(eventId).stream().map(row -> new TicketReportRowResponse(
                row.getId(), row.getTicketCode(), row.getTicketTypeName(), row.getTicketPrice(),
                row.getStatus(), row.getQrToken(), row.getQrImageUrl(), row.getCheckedInAt(),
                row.getHolderName(), row.getHolderEmail(), row.getRegistrationId(),
                row.getSeatKey(), row.getSeatLabel())).toList();
    }

    private void lockEvent(UUID eventId) {
        entityManager.createNativeQuery("select pg_advisory_xact_lock(hashtextextended(cast(:eventId as text), 0))")
                .setParameter("eventId", eventId.toString()).getSingleResult();
    }

    private void validateIssuance(UUID eventId, List<TicketLineRequest> lines) {
        for (TicketLineRequest line : lines) {
            TicketType type = findType(line.getTicketTypeId()); belongs(type, eventId); saleable(type);
            if (line.getQuantity() > type.getTotalQuantity() - type.getSoldQuantity())
                throw conflict("FULFILLMENT_CAPACITY_CONFLICT", "Not enough tickets remain");
            if (line.getQuantity() > type.getMaxPerOrder())
                throw conflict("MAX_PER_ORDER_EXCEEDED", "Maximum tickets per order");
        }
    }

    private void validateRepair(UUID eventId, List<TicketLineRequest> lines) {
        for (TicketLineRequest line : lines) {
            TicketType type = findType(line.getTicketTypeId()); belongs(type, eventId);
            if (line.getQuantity() > type.getTotalQuantity() - type.getSoldQuantity())
                throw conflict("FULFILLMENT_CAPACITY_CONFLICT", "Not enough tickets remain");
        }
    }

    private TicketType findType(UUID id) { return typesRepository.findById(id).orElseThrow(() -> nf("Ticket type not found: " + id)); }
    private void belongs(TicketType type, UUID eventId) { if (!eventId.equals(type.getEventId())) throw bad("Ticket type does not belong to event"); }
    private void saleable(TicketType type) {
        Instant now = Instant.now();
        if (!type.isActive() || (type.getSaleStartDate() != null && now.isBefore(type.getSaleStartDate()))
                || (type.getSaleEndDate() != null && !now.isBefore(type.getSaleEndDate())))
            throw conflict("TICKETS_NOT_ON_SALE", "Ticket type is not available");
    }
    private List<TicketLineRequest> norm(List<TicketLineRequest> lines) {
        try { return CanonicalTicketLines.normalize(lines); } catch (IllegalArgumentException e) { throw bad(e.getMessage()); }
    }
    private void validateCreateType(CreateTicketTypeRequest request) {
        if (request == null) throw bad("Ticket type is required");
        validateTypeValues(request.getName(), nz(request.getPrice()), request.getTotalQuantity(),
                request.getMaxPerOrder() == null ? 10 : request.getMaxPerOrder(), request.getSaleStartDate(), request.getSaleEndDate());
    }
    private void validateTypeValues(String name, BigDecimal price, Integer total, int max, Instant start, Instant end) {
        if (name == null || name.isBlank()) throw bad("Ticket type name is required");
        if (price == null || price.signum() < 0) throw bad("Ticket price must be non-negative");
        if (total == null || total < 0) throw bad("Ticket capacity must be non-negative");
        if (max < 1) throw bad("maxPerOrder must be positive");
        if (start != null && end != null && !start.isBefore(end)) throw bad("Sale start date must be before sale end date");
    }
    private boolean matches(List<Ticket> actual, List<TicketLineRequest> wanted) {
        Map<UUID, Integer> counts = new HashMap<>();
        actual.forEach(ticket -> counts.merge(ticket.getTicketTypeId(), 1, Integer::sum));
        Map<UUID, Integer> expected = wanted.stream().collect(Collectors.toMap(TicketLineRequest::getTicketTypeId, TicketLineRequest::getQuantity));
        if (!counts.equals(expected)) return false;
        boolean hasSeats = wanted.stream().anyMatch(l -> l.getSeatKeys() != null && !l.getSeatKeys().isEmpty());
        if (!hasSeats) return true;
        Map<UUID, List<String>> actualSeats = new HashMap<>();
        for (Ticket t : actual) {
            if (t.getSeatKey() != null) {
                actualSeats.computeIfAbsent(t.getTicketTypeId(), k -> new ArrayList<>()).add(t.getSeatKey());
            }
        }
        for (TicketLineRequest line : wanted) {
            List<String> want = line.getSeatKeys() == null ? List.of() : line.getSeatKeys().stream().sorted().toList();
            List<String> got = actualSeats.getOrDefault(line.getTicketTypeId(), List.of()).stream().sorted().toList();
            if (!want.equals(got)) return false;
        }
        return true;
    }
    private Map<String, Object> typeMap(TicketType type) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", type.getId()); map.put("event_id", type.getEventId()); map.put("name", type.getName());
        map.put("description", type.getDescription()); map.put("price", type.getPrice()); map.put("total_quantity", type.getTotalQuantity());
        map.put("sold_quantity", type.getSoldQuantity()); map.put("max_per_order", type.getMaxPerOrder());
        map.put("sale_start_date", type.getSaleStartDate()); map.put("sale_end_date", type.getSaleEndDate());
        map.put("is_active", type.isActive()); map.put("created_at", type.getCreatedAt()); map.put("updated_at", type.getUpdatedAt());
        return map;
    }
    private TicketItemResponse item(TicketRowProjection row) {
        return new TicketItemResponse(row.getId(), row.getTicketCode(), row.getTicketTypeName(), row.getTicketPrice(),
                row.getStatus(), row.getQrToken(), row.getQrImageUrl(), row.getCheckedInAt(),
                row.getHolderName(), row.getHolderEmail(), row.getSeatKey(), row.getSeatLabel());
    }
    private static String value(String value, String fallback) { return value == null ? fallback : value; }
    private static BigDecimal nz(BigDecimal value) { return value == null ? BigDecimal.ZERO : value; }
    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private static UUID uuid(Map<String, Object> map, String key) { return (UUID) map.get(key); }
    private static String str(Map<String, Object> map, String key) { return map.get(key) == null ? null : String.valueOf(map.get(key)); }
    private static Integer integer(Map<String, Object> map, String key) { return ((Number) map.get(key)).intValue(); }
    private static BigDecimal dec(Map<String, Object> map, String key) { return map.get(key) == null ? BigDecimal.ZERO : (BigDecimal) map.get(key); }
    private static Boolean bool(Map<String, Object> map, String key) { return (Boolean) map.get(key); }
    private static Instant instant(Map<String, Object> map, String key) { return (Instant) map.get(key); }
    private static ResponseStatusException bad(String message) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, message); }
    private static ResponseStatusException conflict(String message) { return new ResponseStatusException(HttpStatus.CONFLICT, message); }
    private static ResponseStatusException conflict(String code, String message) { return new TicketConflictException(code, message); }
    private static ResponseStatusException nf(String message) { return new ResponseStatusException(HttpStatus.NOT_FOUND, message); }
    private static ResponseStatusException review() { return conflict("TICKET_ISSUANCE_PAYLOAD_MISMATCH", "Issuance payload does not match"); }
}
