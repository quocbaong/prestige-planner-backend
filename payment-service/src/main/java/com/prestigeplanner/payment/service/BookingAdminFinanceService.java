package com.prestigeplanner.payment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.payment.client.BookingUserClient;
import com.prestigeplanner.payment.client.EventDirectoryClient;
import com.prestigeplanner.payment.client.EventDirectoryClient.EventSnapshot;
import com.prestigeplanner.payment.client.MarketplaceBookingClient;
import com.prestigeplanner.payment.client.MarketplaceBookingClient.Eligibility;
import com.prestigeplanner.payment.entity.BookingSettlement;
import com.prestigeplanner.payment.entity.EscrowHold;
import com.prestigeplanner.payment.kafka.event.KafkaEventEnvelope;
import com.prestigeplanner.payment.repository.BookingSettlementRepository;
import com.prestigeplanner.payment.repository.EscrowHoldRepository;
import com.prestigeplanner.payment.repository.PaymentAuthorizationRepository;
import com.prestigeplanner.payment.repository.PaymentOutboxRepository;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class BookingAdminFinanceService {
    private static final Set<String> ESCROW_STATUSES = Set.of("HELD", "RELEASED", "REFUND_PENDING", "REFUNDED");

    private final EscrowHoldRepository holds;
    private final BookingSettlementRepository settlements;
    private final PaymentAuthorizationRepository authorizations;
    private final EscrowService escrow;
    private final BookingUserClient users;
    private final PaymentOutboxRepository outbox;
    private final ObjectMapper json;
    private final EventDirectoryClient events;
    private final MarketplaceBookingClient marketplace;

    public BookingAdminFinanceService(EscrowHoldRepository holds, BookingSettlementRepository settlements,
            PaymentAuthorizationRepository authorizations, EscrowService escrow, BookingUserClient users,
            PaymentOutboxRepository outbox, ObjectMapper json) {
        this(holds, settlements, authorizations, escrow, users, outbox, json, null, null);
    }

    @Autowired
    public BookingAdminFinanceService(EscrowHoldRepository holds, BookingSettlementRepository settlements,
            PaymentAuthorizationRepository authorizations, EscrowService escrow, BookingUserClient users,
            PaymentOutboxRepository outbox, ObjectMapper json, EventDirectoryClient events,
            MarketplaceBookingClient marketplace) {
        this.holds = holds;
        this.settlements = settlements;
        this.authorizations = authorizations;
        this.escrow = escrow;
        this.users = users;
        this.outbox = outbox;
        this.json = json;
        this.events = events;
        this.marketplace = marketplace;
    }

    public record RefundRow(UUID holdId, String bookingId, UUID eventId, BigDecimal amount, String reason,
            UUID organizerId, String organizerName, String bankName, String bankAccount, String bankOwner,
            boolean bankAccountAvailable, Instant frozenAt, Instant refundedAt) { }

    public record ShortfallRow(String bookingId, UUID eventId, UUID organizerId, String organizerName, UUID vendorId,
            BigDecimal shortfallAmount, Instant settledAt, Instant lastRemindedAt, Instant paidAt) { }

    public record BookingEscrowRow(UUID holdId, UUID registrationId, String bookingId, UUID eventId, String eventTitle,
            String eventStatus, Instant eventEndDate, UUID organizerId, String organizerName, UUID vendorId,
            String vendorName, String paymentKind, BigDecimal amount, BigDecimal takenFromTickets,
            BigDecimal shortfallAmount, Instant shortfallPaidAt, BigDecimal feeAmount, BigDecimal netAmount,
            String status, boolean settleEligible, String settlementOutcome, String statusNote,
            Instant heldAt, Instant releasedAt, Instant updatedAt) { }

    private String name(UUID id) {
        if (id == null) return null;
        try { return users.name(id); } catch (RuntimeException ex) { return null; }
    }

    private String cachedName(UUID id, Map<UUID, Optional<String>> cache) {
        if (id == null) return null;
        return cache.computeIfAbsent(id, key -> Optional.ofNullable(name(key))).orElse(null);
    }

    private EventSnapshot cachedEvent(UUID eventId, Map<UUID, Optional<EventSnapshot>> cache) {
        if (eventId == null || events == null) return null;
        return cache.computeIfAbsent(eventId, key -> {
            try { return Optional.ofNullable(events.get(key)); }
            catch (RuntimeException ex) { return Optional.empty(); }
        }).orElse(null);
    }

    public EscrowService.PageResult<BookingEscrowRow> bookingEscrows(String status, int page, int size) {
        String filter = status == null || status.isBlank() ? "HELD" : status.trim().toUpperCase(Locale.ROOT);
        if (!ESCROW_STATUSES.contains(filter))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Trạng thái ký quỹ không hợp lệ");
        if (page < 0 || size < 1 || size > 50)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tham số phân trang không hợp lệ (tối đa 50)");

        Page<EscrowHold> found = holds.findBookingEscrowHolds(filter, PageRequest.of(page, size));
        Map<UUID, Optional<String>> userNames = new HashMap<>();
        Map<UUID, Optional<EventSnapshot>> eventCache = new HashMap<>();

        List<BookingEscrowRow> rows = found.getContent().stream().map(h -> {
            UUID eventId = authorizations.findByRegistrationId(h.getRegistrationId())
                    .map(a -> a.getEventId()).orElse(null);
            EventSnapshot event = cachedEvent(eventId, eventCache);
            BigDecimal amount = h.getAmount() == null ? BigDecimal.ZERO : h.getAmount();
            BigDecimal takenFromTickets = BigDecimal.ZERO;
            BigDecimal shortfallAmount = BigDecimal.ZERO;
            Instant shortfallPaidAt = null;
            BigDecimal fee;
            BigDecimal net;
            BookingSettlement settled = ("RELEASED".equals(filter) && h.getBookingId() != null)
                    ? settlements.findById(h.getBookingId()).orElse(null)
                    : null;
            if ("RELEASED".equals(filter)) {
                if (settled != null) {
                    takenFromTickets = settled.getTakenFromTickets() == null ? BigDecimal.ZERO : settled.getTakenFromTickets();
                    shortfallAmount = settled.getShortfallAmount() == null ? BigDecimal.ZERO : settled.getShortfallAmount();
                    shortfallPaidAt = settled.getShortfallPaidAt();
                    fee = settled.getFeeAmount() != null ? settled.getFeeAmount()
                            : (h.getFeeAmount() != null ? h.getFeeAmount() : escrow.fee(amount));
                    net = settled.getNetAmount() != null ? settled.getNetAmount()
                            : (h.getNetAmount() != null ? h.getNetAmount() : amount.subtract(fee).max(BigDecimal.ZERO));
                } else {
                    fee = h.getFeeAmount() != null ? h.getFeeAmount() : escrow.fee(amount);
                    net = h.getNetAmount() != null ? h.getNetAmount() : amount.subtract(fee).max(BigDecimal.ZERO);
                }
            } else if ("HELD".equals(filter)) {
                fee = escrow.fee(amount);
                net = amount.subtract(fee).max(BigDecimal.ZERO);
            } else {
                fee = BigDecimal.ZERO;
                net = BigDecimal.ZERO;
            }

            boolean settleEligible = false;
            String settlementOutcome = null;
            String statusNote = null;

            if ("HELD".equals(filter)) {
                Eligibility eligibility = null;
                if (marketplace != null && h.getBookingId() != null && !h.getBookingId().isBlank()) {
                    try { eligibility = marketplace.eligibility(h.getBookingId()); }
                    catch (RuntimeException ignored) { /* Keep safe read-only fallback */ }
                }
                if (eligibility != null) {
                    settlementOutcome = eligibility.outcome();
                    if ("SETTLE".equals(eligibility.outcome())) {
                        settleEligible = true;
                        statusNote = "Đã nghiệm thu — sẵn sàng quyết toán cho NCC";
                    } else if ("FORFEIT".equals(eligibility.outcome())) {
                        settleEligible = true;
                        statusNote = "Đơn hủy tính mất cọc — sẵn sàng quyết toán cho NCC";
                    } else if ("REFUND".equals(eligibility.outcome())) {
                        statusNote = eligibility.reason() != null && !eligibility.reason().isBlank()
                                ? eligibility.reason()
                                : "Đơn hủy / hoàn cọc — đang chuyển sang chờ hoàn cho BTC";
                    } else if (eligibility.reason() != null && !eligibility.reason().isBlank()) {
                        statusNote = eligibility.reason();
                    }
                }
                if (statusNote == null) {
                    statusNote = (event != null && !"COMPLETED".equals(event.status()))
                            ? "Đang giữ cọc — tự động quyết toán sau khi sự kiện xong & nghiệm thu"
                            : "Đang giữ cọc — chờ nghiệm thu dịch vụ";
                }
            } else if ("RELEASED".equals(filter)) {
                settlementOutcome = settled == null ? "SETTLED" : settled.getOutcome();
                statusNote = "FORFEITED".equals(settlementOutcome)
                        ? "Đã giải phóng cọc (bồi thường hủy đơn cho NCC)"
                        : "Đã quyết toán & giải phóng về ví Nhà cung cấp";
            } else if ("REFUND_PENDING".equals(filter)) {
                statusNote = holds.findRefundTransition(h.getId(), "REFUND_PENDING")
                        .map(EscrowHoldRepository.RefundTransition::getReason)
                        .filter(r -> !r.isBlank())
                        .orElse("Đóng băng cọc — chờ Admin chuyển khoản hoàn cho BTC");
            } else if ("REFUNDED".equals(filter)) {
                statusNote = holds.findRefundTransition(h.getId(), "REFUNDED")
                        .map(EscrowHoldRepository.RefundTransition::getReason)
                        .filter(r -> !r.isBlank())
                        .orElse("Đã hoàn trả tiền cọc cho Nhà tổ chức");
            }

            return new BookingEscrowRow(
                    h.getId(),
                    h.getRegistrationId(),
                    h.getBookingId(),
                    eventId,
                    event == null ? null : event.title(),
                    event == null ? null : event.status(),
                    event == null ? null : event.endDate(),
                    h.getOrganizerId(),
                    cachedName(h.getOrganizerId(), userNames),
                    h.getVendorId(),
                    cachedName(h.getVendorId(), userNames),
                    h.getPaymentKind() == null ? "DEPOSIT" : h.getPaymentKind(),
                    amount,
                    takenFromTickets,
                    shortfallAmount,
                    shortfallPaidAt,
                    fee,
                    net,
                    h.getStatus(),
                    settleEligible,
                    settlementOutcome,
                    statusNote,
                    h.getHeldAt(),
                    h.getReleasedAt(),
                    h.getUpdatedAt());
        }).toList();

        return new EscrowService.PageResult<>(rows, found.getNumber(), found.getTotalPages(), found.getTotalElements());
    }

    public List<RefundRow> refunds(String status) {
        if (!Set.of("REFUND_PENDING", "REFUNDED").contains(status))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Trạng thái hoàn tiền không hợp lệ");
        return holds.findBookingRefunds(status).stream().map(h -> {
            var frozen=holds.findRefundTransition(h.getId(), "REFUND_PENDING").orElse(null);
            var refunded=holds.findRefundTransition(h.getId(), "REFUNDED").orElse(null);
            BookingUserClient.Bank bank;
            try { bank=users.bank(h.getOrganizerId()); } catch (RuntimeException ex) { bank=null; }
            UUID event=authorizations.findByRegistrationId(h.getRegistrationId()).map(a -> a.getEventId()).orElse(null);
            return new RefundRow(h.getId(), h.getBookingId(), event, h.getAmount(), frozen == null ? null : frozen.getReason(),
                    h.getOrganizerId(), name(h.getOrganizerId()), bank == null ? null : bank.bankName(),
                    bank == null ? null : bank.accountNumber(), bank == null ? null : bank.accountOwner(), bank != null,
                    frozen == null ? null : frozen.getOccurredAt(), refunded == null ? null : refunded.getOccurredAt());
        }).toList();
    }
    public List<ShortfallRow> shortfalls(String status) {
        if (!Set.of("OPEN", "PAID").contains(status))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Trạng thái khoản thiếu không hợp lệ");
        return settlements.findShortfalls(status).stream().map(s -> new ShortfallRow(s.getBookingId(), s.getEventId(),
                s.getOrganizerId(), name(s.getOrganizerId()), s.getVendorId(), s.getShortfallAmount(), s.getSettledAt(),
                s.getLastRemindedAt(), s.getShortfallPaidAt())).toList();
    }
    @Transactional
    public Map<String, String> confirm(UUID id, UUID admin, String note) {
        if (note == null || note.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Vui lòng nhập ghi chú hoàn tiền");
        EscrowHold hold=holds.lockById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Không tìm thấy khoản đặt cọc"));
        if (!"SERVICE_BOOKING".equals(hold.getPurpose())) throw new ResponseStatusException(HttpStatus.CONFLICT, "Khoản tiền không phải đặt cọc dịch vụ");
        if ("REFUNDED".equals(hold.getStatus())) return Map.of("status", "REFUNDED");
        if (!"REFUND_PENDING".equals(hold.getStatus())) throw new ResponseStatusException(HttpStatus.CONFLICT, "Khoản đặt cọc không chờ hoàn tiền");
        String clean=note.trim();
        escrow.refund(hold.getRegistrationId(), admin, clean);
        Instant now=Instant.now();
        Map<String,Object> event=new LinkedHashMap<>();
        event.put("bookingId", hold.getBookingId()); event.put("amount", hold.getAmount()); event.put("note", clean); event.put("refundedAt", now.toString());
        append("marketplace.booking.refunded", hold.getRegistrationId(), event);
        Map<String,Object> notice=new LinkedHashMap<>(event); notice.put("organizerId", hold.getOrganizerId());
        append("booking.deposit-refunded", hold.getRegistrationId(), notice);
        return Map.of("status", "REFUNDED");
    }
    @Transactional
    public void remind(String bookingId) {
        if (settlements.claimReminder(bookingId) != 1) return;
        BookingSettlement s=settlements.findById(bookingId).orElseThrow();
        Map<String,Object> payload=new LinkedHashMap<>();
        payload.put("bookingId", bookingId); payload.put("eventId", s.getEventId()); payload.put("organizerId", s.getOrganizerId());
        payload.put("vendorId", s.getVendorId()); payload.put("shortfallAmount", s.getShortfallAmount());
        UUID aggregate=UUID.nameUUIDFromBytes(bookingId.getBytes(StandardCharsets.UTF_8));
        append("booking.shortfall-reminder", aggregate, payload);
        append("booking.shortfall-reminder.admin", aggregate, payload);
    }
    private void append(String type, UUID aggregate, Map<String,Object> payload) {
        UUID id=UUID.randomUUID();
        try { outbox.append(id, type, aggregate, json.writeValueAsString(new KafkaEventEnvelope<>(id, type, "v1",
                Instant.now().toString(), "payment-service", aggregate.toString(), aggregate, payload))); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Không thể tạo thông báo", ex); }
    }
}
