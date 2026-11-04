package com.prestigeplanner.payment.service;

import com.prestigeplanner.payment.client.EventDirectoryClient;
import com.prestigeplanner.payment.client.EventDirectoryClient.EventSnapshot;
import com.prestigeplanner.payment.entity.EscrowHold;
import com.prestigeplanner.payment.entity.LedgerAccount;
import com.prestigeplanner.payment.entity.PaymentAuthorization;
import com.prestigeplanner.payment.dto.response.EscrowHoldResponse;
import com.prestigeplanner.payment.repository.EscrowHoldRepository;
import com.prestigeplanner.payment.repository.OrganizerFinanceBalanceRepository;
import com.prestigeplanner.payment.repository.PaymentAuthorizationRepository;
import com.prestigeplanner.payment.repository.PaymentSettingsRepository;
import com.prestigeplanner.payment.repository.PaymentTransactionRepository;
import com.prestigeplanner.payment.service.JournalService.Posting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The escrow state machine. Money that a verified payment brought in is not the organizer's yet: it sits
 * on {@code ESCROW_LIABILITY} until an admin releases it, and only the release splits it into the platform
 * fee and what the organizer may withdraw.
 *
 * <p>Only the edges whose money rule is implemented here are accepted. A freeze or a refund has a posting
 * of its own and will arrive with it; recording the status without the posting would be a promise the
 * books do not keep.
 *
 * <p>Every transition writes one audit row carrying the actor, the reason and the journal entry that
 * moved the money, which is the only thing that makes a release explainable months later.
 */
@Service
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class EscrowService {
    private static final Logger log = LoggerFactory.getLogger(EscrowService.class);

    private static final Map<String, Set<String>> ALLOWED = Map.of(
            "PENDING", Set.of("HELD"),
            "HELD", Set.of("RELEASED"));

    private final EscrowHoldRepository holds;
    private final JournalService journal;
    private final OrganizerFinanceBalanceRepository balances;
    private final PaymentSettingsRepository settings;
    private final PaymentTransactionRepository transactions;
    private final PaymentAuthorizationRepository authorizations;
    private final EventDirectoryClient events;
    private final TransactionOperations tx;

    public EscrowService(EscrowHoldRepository holds, JournalService journal,
                         OrganizerFinanceBalanceRepository balances, PaymentSettingsRepository settings,
                         PaymentTransactionRepository transactions,
                         PaymentAuthorizationRepository authorizations, EventDirectoryClient events,
                         TransactionOperations tx) {
        this.holds = holds;
        this.journal = journal;
        this.balances = balances;
        this.settings = settings;
        this.transactions = transactions;
        this.authorizations = authorizations;
        this.events = events;
        this.tx = tx;
    }

    /** What a release did, so the admin screen can show the split instead of having to re-read the ledger. */
    public record EscrowRelease(UUID holdId, UUID registrationId, String status, BigDecimal amount,
                                BigDecimal fee, BigDecimal net) { }

    public record PageResult<T>(List<T> content, int page, int totalPages, long totalElements) { }
    public record EventEscrowSummary(UUID eventId, String eventTitle, Instant eventEndDate, String eventStatus,
                                     long count, BigDecimal amount, BigDecimal feeAmount, BigDecimal netAmount,
                                     String status, boolean releaseEligible, String releaseBlockedReason) { }

    private static String escrowStatus(String status) {
        String value = status == null ? "HELD" : status.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("HELD", "RELEASED").contains(value))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid escrow status");
        return value;
    }

    private static PageRequest escrowPage(int page, int size) {
        if (page < 0 || size < 1 || size > 50)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid page or size (maximum 50)");
        return PageRequest.of(page, size);
    }

    private static <T> PageResult<T> pageResult(Page<T> page) {
        return new PageResult<>(page.getContent(), page.getNumber(), page.getTotalPages(), page.getTotalElements());
    }

    public PageResult<EventEscrowSummary> listEvents(String status, int page, int size) {
        String filter = escrowStatus(status);
        Page<EscrowHoldRepository.EventEscrowSummary> summaries =
                holds.summarizeByEvent(filter, commissionRate(), escrowPage(page, size));
        return pageResult(summaries.map(summary -> {
            EventSnapshot event = null;
            if (summary.getEventId() != null) {
                try { event = events.get(summary.getEventId()); }
                catch (ResponseStatusException ignored) { /* Report the group as unavailable. */ }
            }
            String blocked = eventEligibility(event);
            if (blocked == null && (summary.getOrganizerCount() != 1
                    || !event.organizerId().toString().equals(summary.getOrganizerId())))
                blocked = "Không thể xác minh sự kiện và nhà tổ chức";
            BigDecimal fee = summary.getFeeAmount();
            return new EventEscrowSummary(summary.getEventId(), event == null ? null : event.title(),
                    event == null ? null : event.endDate(), event == null ? null : event.status(),
                    summary.getHoldCount(), summary.getAmount(), fee, summary.getAmount().subtract(fee),
                    filter, "HELD".equals(filter) && blocked == null, blocked);
        }));
    }

    public PageResult<EscrowHoldResponse> listEventHolds(UUID eventId, String status, int page, int size) {
        String filter = escrowStatus(status);
        BigDecimal rate = commissionRate();
        PageRequest request = escrowPage(page, size);
        Page<EscrowHold> found = eventId == null ? holds.findUnidentifiedHolds(filter, request)
                : holds.findEventHolds(filter, eventId, request);
        return pageResult(found.map(h -> {
            BigDecimal fee = "RELEASED".equals(filter) ? h.getFeeAmount() : fee(h.getAmount(), rate);
            BigDecimal net = "RELEASED".equals(filter) ? h.getNetAmount() : h.getAmount().subtract(fee);
            return EscrowHoldResponse.builder().id(h.getId()).registrationId(h.getRegistrationId())
                    .organizerId(h.getOrganizerId()).eventId(eventId).amount(h.getAmount())
                    .feeAmount(fee).netAmount(net).status(h.getStatus()).heldAt(h.getHeldAt())
                    .releasedAt(h.getReleasedAt()).updatedAt(h.getUpdatedAt()).build();
        }));
    }

    /**
     * Called from capture, inside capture's transaction: the payment is verified, so the money is held.
     * A replayed capture finds the hold already there and writes no second transition.
     *
     * @return the hold id, new or pre-existing
     */
    @Transactional
    public UUID hold(UUID registrationId, UUID organizerId, BigDecimal amount, UUID journalEntryId) {
        UUID id = UUID.randomUUID();
        if (holds.insertIfNew(id, registrationId, organizerId, amount) == 0) {
            return holds.findByRegistrationId(registrationId).map(EscrowHold::getId).orElse(id);
        }
        holds.insertTransition(UUID.randomUUID(), id, "PENDING", "HELD", null,
                "Payment verified; funds held in escrow", journalEntryId);
        return id;
    }

    @Transactional
    public EscrowRelease release(UUID holdId, UUID actorId, String reason) {
        return transition(holdId, "RELEASED", actorId, reason);
    }

    /** Verify the event outside the transaction, then release its holds atomically. */
    @Transactional(propagation = Propagation.NEVER)
    public List<EscrowRelease> releaseEvent(UUID eventId, UUID actorId, String reason) {
        if (actorId == null) throw new IllegalArgumentException("An escrow transition needs the admin who made it");
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("An escrow transition needs a reason");
        EventSnapshot event = events.get(eventId);
        String blocked = eventEligibility(event);
        if (blocked != null) throw new ResponseStatusException(HttpStatus.CONFLICT, blocked);
        return tx.execute(status -> {
            List<UUID> holdIds = holds.findHeldIdsByEventId(eventId);
            if (holdIds.isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT, "No held escrow for this event");
            return holdIds.stream().map(id -> transition(id, "RELEASED", actorId, reason, event)).toList();
        });
    }

    public List<EscrowHoldResponse> listHolds(String status) {
        String filterStatus = status == null || status.isBlank() ? "HELD" : status.trim().toUpperCase(Locale.ROOT);
        Map<UUID, EventSnapshot> eventCache = new HashMap<>();
        return holds.findByStatusOrderByHeldAtDesc(filterStatus).stream().map(h -> {
            PaymentAuthorization auth = authorizations.findByRegistrationId(h.getRegistrationId()).orElse(null);
            EventSnapshot event = null;
            if (auth != null && auth.getEventId() != null) {
                if (!eventCache.containsKey(auth.getEventId())) {
                    try { eventCache.put(auth.getEventId(), events.get(auth.getEventId())); }
                    catch (ResponseStatusException ignored) { eventCache.put(auth.getEventId(), null); }
                }
                event = eventCache.get(auth.getEventId());
            }
            String eligibility = eligibility(h, event);
            BigDecimal fee = h.getFeeAmount() != null && h.getFeeAmount().signum() > 0 ? h.getFeeAmount() : fee(h.getAmount());
            BigDecimal net = h.getNetAmount() != null && h.getNetAmount().signum() > 0 ? h.getNetAmount() : h.getAmount().subtract(fee);
            return EscrowHoldResponse.builder()
                    .id(h.getId())
                    .registrationId(h.getRegistrationId())
                    .organizerId(h.getOrganizerId())
                    .eventId(auth == null ? null : auth.getEventId())
                    .eventTitle(event == null ? null : event.title())
                    .eventEndDate(event == null ? null : event.endDate())
                    .eventStatus(event == null ? null : event.status())
                    .releaseEligible("HELD".equals(h.getStatus()) && eligibility == null)
                    .releaseBlockedReason(eligibility)
                    .amount(h.getAmount())
                    .feeAmount(fee)
                    .netAmount(net)
                    .status(h.getStatus())
                    .heldAt(h.getHeldAt())
                    .releasedAt(h.getReleasedAt())
                    .updatedAt(h.getUpdatedAt())
                    .build();
        }).toList();
    }

    /**
     * @throws ResponseStatusException 409 when the edge is not allowed or the hold was already released,
     *                                  404 when the hold does not exist
     */
    @Transactional
    public EscrowRelease transition(UUID holdId, String requested, UUID actorId, String reason) {
        return transition(holdId, requested, actorId, reason, null);
    }

    private EscrowRelease transition(UUID holdId, String requested, UUID actorId, String reason, EventSnapshot verifiedEvent) {
        if (actorId == null) throw new IllegalArgumentException("An escrow transition needs the admin who made it");
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("An escrow transition needs a reason");
        EscrowHold hold = holds.findById(holdId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Escrow hold not found: " + holdId));
        String to = requested == null ? "" : requested.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED.getOrDefault(hold.getStatus(), Set.of()).contains(to)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Escrow hold " + holdId + " cannot move from " + hold.getStatus() + " to " + to);
        }

        PaymentAuthorization auth = authorizations.findByRegistrationId(hold.getRegistrationId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Cannot identify event for escrow hold"));
        if (auth.getEventId() == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot identify event for escrow hold");
        if (verifiedEvent != null && !auth.getEventId().equals(verifiedEvent.eventId()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Escrow hold belongs to another event");
        EventSnapshot event = verifiedEvent == null ? events.get(auth.getEventId()) : verifiedEvent;
        String blocked = eligibility(hold, event);
        if (blocked != null) throw new ResponseStatusException(HttpStatus.CONFLICT, blocked);

        BigDecimal amount = hold.getAmount();
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalStateException("Escrow hold " + holdId + " carries no money to release");
        }
        BigDecimal fee = fee(amount);
        BigDecimal net = amount.subtract(fee);
        // The debit is the whole hold and the credits are carved out of it, so the entry balances by
        // construction instead of by hoping the fee and the remainder add up.
        List<Posting> postings = new ArrayList<>();
        postings.add(Posting.debit(LedgerAccount.ESCROW_LIABILITY, hold.getOrganizerId(), amount));
        if (fee.signum() > 0) postings.add(Posting.credit(LedgerAccount.PLATFORM_FEE_REVENUE, null, fee));
        if (net.signum() > 0) postings.add(Posting.credit(LedgerAccount.ORGANIZER_PAYABLE, hold.getOrganizerId(), net));

        UUID entry = journal.postEntry("ESCROW_RELEASE", "ESCROW_HOLD", holdId, "escrow-release:" + holdId,
                "Escrow released for registration " + hold.getRegistrationId() + ": " + reason, postings);
        if (entry == null) {
            // The idempotency key was already used, so the money has moved before and only the status can
            // be behind. Answering 409 is the truth: this call did not release anything.
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Escrow hold " + holdId + " was already released");
        }
        if (holds.markReleased(holdId, fee, net) != 1) {
            // The ledger has posted but the row would not move: refuse rather than leave the two apart.
            throw new IllegalStateException("Escrow hold " + holdId + " changed while it was being released");
        }
        balances.restoreAvailable(hold.getOrganizerId(), net);
        recordPlatformFee(hold, fee);
        holds.insertTransition(UUID.randomUUID(), holdId, hold.getStatus(), to, actorId, reason, entry);
        return new EscrowRelease(holdId, hold.getRegistrationId(), to, amount, fee, net);
    }

    private String eligibility(EscrowHold hold, EventSnapshot event) {
        if (event == null || event.organizerId() == null || !event.organizerId().equals(hold.getOrganizerId()))
            return "Không thể xác minh sự kiện và nhà tổ chức";
        return eventEligibility(event);
    }

    private String eventEligibility(EventSnapshot event) {
        if (event == null || event.organizerId() == null)
            return "Không thể xác minh sự kiện và nhà tổ chức";
        if (event.startDate() == null || event.endDate() == null || event.endDate().isBefore(event.startDate()))
            return "Thời gian sự kiện không hợp lệ";
        if (event.endDate().isAfter(Instant.now())) return "Sự kiện chưa kết thúc";
        if (!"COMPLETED".equals(event.status())) return "Sự kiện chưa ở trạng thái hoàn thành";
        return null;
    }

    private void recordPlatformFee(EscrowHold hold, BigDecimal fee) {
        if (fee.signum() <= 0) return;
        PaymentAuthorization authorization = authorizations.findByRegistrationId(hold.getRegistrationId()).orElse(null);
        UUID userId = authorization != null && authorization.getUserId() != null
                ? authorization.getUserId() : hold.getOrganizerId();
        UUID eventId = authorization == null ? null : authorization.getEventId();
        UUID id = UUID.nameUUIDFromBytes(("platform-fee:" + hold.getId()).getBytes(StandardCharsets.UTF_8));
        transactions.insertPlatformFee(id, userId, hold.getOrganizerId(), eventId, fee,
                "Platform commission for registration " + hold.getRegistrationId(),
                hold.getRegistrationId().toString());
    }

    /**
     * The platform's cut, read from the one setting that owns it. A rate that cannot be parsed releases
     * without a fee rather than refusing money the organizer has already earned -- and says so in the log,
     * because a silent zero here would hide a mistyped setting forever.
     */
    private BigDecimal fee(BigDecimal amount) {
        return fee(amount, commissionRate());
    }

    private BigDecimal commissionRate() {
        String configured = settings.findPaymentOwned().get("finance.commissionRate");
        if (configured == null || configured.isBlank()) return BigDecimal.ZERO;
        BigDecimal rate;
        try {
            rate = new BigDecimal(configured.trim());
        } catch (NumberFormatException notANumber) {
            log.warn("finance.commissionRate is not a number ({}); releasing without a platform fee", configured);
            return BigDecimal.ZERO;
        }
        return rate;
    }

    private BigDecimal fee(BigDecimal amount, BigDecimal rate) {
        BigDecimal fee = amount.multiply(rate).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        // A rate above 100 would otherwise ask the organizer to hand back money they never received.
        return fee.compareTo(amount) > 0 ? amount : fee;
    }
}
