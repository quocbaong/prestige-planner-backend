package com.prestigeplanner.payment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.payment.client.MarketplaceBookingClient;
import com.prestigeplanner.payment.client.MarketplaceBookingClient.Eligibility;
import com.prestigeplanner.payment.entity.BookingSettlement;
import com.prestigeplanner.payment.entity.EscrowHold;
import com.prestigeplanner.payment.entity.LedgerAccount;
import com.prestigeplanner.payment.kafka.event.KafkaEventEnvelope;
import com.prestigeplanner.payment.repository.*;
import com.prestigeplanner.payment.service.JournalService.Posting;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.server.ResponseStatusException;

@Service
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class BookingSettlementService {
    private final MarketplaceBookingClient marketplace;
    private final EscrowHoldRepository holds;
    private final BookingSettlementRepository settlements;
    private final EscrowService escrow;
    private final JournalService journal;
    private final VendorFinanceBalanceRepository balances;
    private final PaymentTransactionRepository transactions;
    private final PaymentOutboxRepository outbox;
    private final ObjectMapper json;
    private final TransactionOperations tx;

    public BookingSettlementService(MarketplaceBookingClient marketplace, EscrowHoldRepository holds,
            BookingSettlementRepository settlements, EscrowService escrow, JournalService journal,
            VendorFinanceBalanceRepository balances, PaymentTransactionRepository transactions,
            PaymentOutboxRepository outbox, ObjectMapper json, TransactionOperations tx) {
        this.marketplace = marketplace; this.holds = holds; this.settlements = settlements; this.escrow = escrow;
        this.journal = journal; this.balances = balances; this.transactions = transactions;
        this.outbox = outbox; this.json = json; this.tx = tx;
    }

    public record Result(String bookingId, String outcome, String reason, BookingSettlement settlement) { }

    public Result settle(String bookingId) {
        Optional<BookingSettlement> existing = settlements.findById(bookingId);
        if (existing.isPresent()) return new Result(bookingId, existing.get().getOutcome(), null, existing.get());
        Eligibility e = marketplace.eligibility(bookingId);
        if ("WAIT".equals(e.outcome())) return new Result(bookingId, "WAIT", e.reason(), null);
        if (!Set.of("SETTLE", "FORFEIT", "REFUND").contains(e.outcome()))
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Không thể xác minh đơn dịch vụ");
        return tx.execute(status -> apply(e));
    }

    private Result apply(Eligibility e) {
        if (e.depositPaymentId() == null || e.eventId() == null || e.organizerId() == null || e.vendorId() == null)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Thông tin đơn dịch vụ không đầy đủ");
        EscrowHold deposit = holds.lockByPaymentId(e.depositPaymentId()).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.CONFLICT, "Không tìm thấy khoản đặt cọc"));
        if (!Objects.equals(deposit.getBookingId(), e.bookingId()) || !Objects.equals(deposit.getOrganizerId(), e.organizerId())
                || !Objects.equals(deposit.getVendorId(), e.vendorId()) || !"SERVICE_BOOKING".equals(deposit.getPurpose())
                || !"DEPOSIT".equals(deposit.getPaymentKind()) || e.depositAmount() == null
                || deposit.getAmount().compareTo(e.depositAmount()) != 0)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Thông tin khoản đặt cọc không khớp");
        Optional<BookingSettlement> existing = settlements.findById(e.bookingId());
        if (existing.isPresent()) return new Result(e.bookingId(), existing.get().getOutcome(), null, existing.get());
        if ("REFUND".equals(e.outcome())) {
            boolean held = "HELD".equals(deposit.getStatus());
            String result = escrow.freezeForRefund(e.depositPaymentId(), e.reason());
            if (held && "REFUND_PENDING".equals(result)) notice("booking.deposit-refund-pending", e, Map.of());
            return new Result(e.bookingId(), "REFUND", e.reason(), null);
        }
        if (!"HELD".equals(deposit.getStatus()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Khoản đặt cọc không còn được giữ");
        if (e.quotedPrice() == null || e.quotedPrice().compareTo(e.depositAmount()) < 0)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Giá đơn dịch vụ không hợp lệ");
        if (settlements.insertIfNew(e.bookingId()) == 0) {
            BookingSettlement previous = settlements.findById(e.bookingId()).orElseThrow();
            return new Result(e.bookingId(), previous.getOutcome(), null, previous);
        }
        EscrowService.EscrowRelease release = escrow.releaseBooking(deposit, "Quyết toán tiền đặt cọc dịch vụ");
        BigDecimal remainder = "SETTLE".equals(e.outcome()) ? e.quotedPrice().subtract(e.depositAmount()) : BigDecimal.ZERO;
        List<EscrowHold> tickets = remainder.signum() > 0
                ? holds.lockHeldTickets(e.eventId(), e.organizerId()) : List.of();
        List<BigDecimal> limits = tickets.stream()
                .map(ticket -> ticket.getAmount().subtract(escrow.fee(ticket.getAmount())).max(BigDecimal.ZERO))
                .toList();
        BigDecimal available = BigDecimal.ZERO;
        for (int i = 0; i < tickets.size(); i++) {
            available = available.add(limits.get(i).subtract(tickets.get(i).getConsumedAmount()).max(BigDecimal.ZERO));
        }
        BigDecimal target = remainder.min(available.setScale(0, RoundingMode.FLOOR));
        BigDecimal taken = BigDecimal.ZERO;
        for (int i = 0; i < tickets.size() && taken.compareTo(target) < 0; i++) {
            EscrowHold ticket = tickets.get(i);
            BigDecimal limit = limits.get(i);
            BigDecimal used = ticket.getConsumedAmount();
            BigDecimal part = limit.subtract(used).max(BigDecimal.ZERO).min(target.subtract(taken));
            if (part.signum() > 0) {
                if (holds.consume(ticket.getId(), part, used, limit) != 1) throw new IllegalStateException("Ticket escrow changed");
                taken = taken.add(part);
            }
        }
        BigDecimal remainderFee = escrow.fee(taken);
        BigDecimal net = release.net().add(taken).subtract(remainderFee);
        BigDecimal totalFee = release.fee().add(remainderFee);
        if (taken.signum() > 0) {
            List<Posting> postings = new ArrayList<>();
            postings.add(Posting.debit(LedgerAccount.ESCROW_LIABILITY, e.organizerId(), taken));
            if (remainderFee.signum() > 0) postings.add(Posting.credit(LedgerAccount.PLATFORM_FEE_REVENUE, null, remainderFee));
            if (taken.compareTo(remainderFee) > 0) postings.add(Posting.credit(LedgerAccount.VENDOR_PAYABLE, e.vendorId(), taken.subtract(remainderFee)));
            UUID ref = UUID.nameUUIDFromBytes(e.bookingId().getBytes(StandardCharsets.UTF_8));
            if (!journal.post("BOOKING_REMAINDER", "BOOKING", ref, "booking-remainder:" + e.bookingId(), "Quyết toán dịch vụ", postings))
                throw new IllegalStateException("Booking remainder already posted");
            if (remainderFee.signum() > 0) transactions.insertPlatformFee(
                    UUID.nameUUIDFromBytes(("booking-remainder-fee:" + e.bookingId()).getBytes(StandardCharsets.UTF_8)),
                    e.organizerId(), e.organizerId(), e.eventId(), remainderFee, "Phí quyết toán dịch vụ", e.bookingId());
        }
        balances.credit(e.vendorId(), e.depositAmount().add(taken), net);
        Instant now = Instant.now();
        String outcome = "SETTLE".equals(e.outcome()) ? "SETTLED" : "FORFEITED";
        BigDecimal shortfall = remainder.subtract(taken);
        BookingSettlement row = BookingSettlement.builder().bookingId(e.bookingId()).eventId(e.eventId())
                .organizerId(e.organizerId()).vendorId(e.vendorId()).outcome(outcome).depositAmount(e.depositAmount())
                .remainderAmount(remainder).takenFromTickets(taken).shortfallAmount(shortfall)
                .feeAmount(totalFee).netAmount(net).settledAt(now).build();
        settlements.save(row);
        Map<String,Object> payload = new LinkedHashMap<>();
        payload.put("bookingId", e.bookingId()); payload.put("outcome", outcome); payload.put("depositAmount", e.depositAmount());
        payload.put("takenFromTickets", taken); payload.put("shortfallAmount", shortfall); payload.put("feeAmount", totalFee);
        payload.put("netAmount", net); payload.put("settledAt", now.toString());
        append("marketplace.booking.settled", e.depositPaymentId(), payload);
        notice("SETTLED".equals(outcome) ? "booking.settled" : "booking.deposit-forfeited", e,
                Map.of("vendorAmount", net, "organizerAmount", taken, "shortfallAmount", shortfall));
        if (shortfall.signum() > 0) notice("booking.shortfall-requested", e, Map.of("shortfallAmount", shortfall));
        return new Result(e.bookingId(), outcome, null, row);
    }

    private void notice(String type, Eligibility e, Map<String, Object> extra) {
        Map<String,Object> payload = new LinkedHashMap<>(extra);
        payload.put("bookingId", e.bookingId()); payload.put("eventId", e.eventId());
        payload.put("organizerId", e.organizerId()); payload.put("vendorId", e.vendorId());
        append(type, e.depositPaymentId(), payload);
    }

    private void append(String type, UUID aggregateId, Map<String, Object> payload) {
        UUID id = UUID.randomUUID();
        try {
            outbox.append(id, type, aggregateId, json.writeValueAsString(new KafkaEventEnvelope<>(id, type, "v1",
                    Instant.now().toString(), "payment-service", aggregateId.toString(), aggregateId, payload)));
        } catch (JsonProcessingException ex) { throw new IllegalStateException("Cannot serialize booking event", ex); }
    }
}
