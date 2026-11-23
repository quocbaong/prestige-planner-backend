package com.prestigeplanner.payment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.payment.client.BookingUserClient;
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
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class BookingAdminFinanceService {
    private final EscrowHoldRepository holds;
    private final BookingSettlementRepository settlements;
    private final PaymentAuthorizationRepository authorizations;
    private final EscrowService escrow;
    private final BookingUserClient users;
    private final PaymentOutboxRepository outbox;
    private final ObjectMapper json;
    public BookingAdminFinanceService(EscrowHoldRepository holds, BookingSettlementRepository settlements,
            PaymentAuthorizationRepository authorizations, EscrowService escrow, BookingUserClient users,
            PaymentOutboxRepository outbox, ObjectMapper json) {
        this.holds=holds; this.settlements=settlements; this.authorizations=authorizations; this.escrow=escrow;
        this.users=users; this.outbox=outbox; this.json=json;
    }
    public record RefundRow(UUID holdId, String bookingId, UUID eventId, BigDecimal amount, String reason,
            UUID organizerId, String organizerName, String bankName, String bankAccount, String bankOwner,
            boolean bankAccountAvailable, Instant frozenAt, Instant refundedAt) { }
    public record ShortfallRow(String bookingId, UUID eventId, UUID organizerId, String organizerName, UUID vendorId,
            BigDecimal shortfallAmount, Instant settledAt, Instant lastRemindedAt, Instant paidAt) { }
    private String name(UUID id) {
        try { return users.name(id); } catch (RuntimeException ex) { return null; }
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
