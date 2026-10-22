package com.prestigeplanner.payment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.payment.client.UserDirectoryClient;
import com.prestigeplanner.payment.dto.request.CreateWithdrawalRequest;
import com.prestigeplanner.payment.dto.response.FinanceOverviewResponse;
import com.prestigeplanner.payment.dto.response.PaymentAuthorizationResponse;
import com.prestigeplanner.payment.dto.response.TransactionResponse;
import com.prestigeplanner.payment.dto.response.WithdrawalResponse;
import com.prestigeplanner.payment.kafka.event.KafkaEventEnvelope;
import com.prestigeplanner.payment.kafka.event.WithdrawalProcessedEvent;
import com.prestigeplanner.payment.provider.PaymentAuthorization;
import com.prestigeplanner.payment.provider.PaymentProviderService;
import com.prestigeplanner.payment.entity.LedgerAccount;
import com.prestigeplanner.payment.entity.PendingTransaction;
import com.prestigeplanner.payment.entity.OrganizerFinanceBalance;
import com.prestigeplanner.payment.repository.OrganizerFinanceBalanceRepository;
import com.prestigeplanner.payment.repository.PaymentAuthorizationRepository;
import com.prestigeplanner.payment.repository.PaymentSettingsRepository;
import com.prestigeplanner.payment.repository.PaymentTransactionRepository;
import com.prestigeplanner.payment.repository.PaymentOutboxRepository;
import com.prestigeplanner.payment.repository.WithdrawalRepository;
import com.prestigeplanner.payment.service.JournalService.Posting;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class PaymentFinanceService {
    private final PaymentAuthorizationRepository authorizations;
    private final PaymentTransactionRepository transactions;
    private final WithdrawalRepository withdrawals;
    private final OrganizerFinanceBalanceRepository balances;
    private final JournalService journal;
    private final PaymentSettingsRepository settings;
    private final PaymentProviderService providers;
    private final PaymentOutboxRepository outbox;
    private final UserDirectoryClient users;
    private final TransactionOperations tx;
    private final ObjectMapper json;
    private final EscrowService escrow;

    public PaymentFinanceService(PaymentAuthorizationRepository authorizations,
                                 PaymentTransactionRepository transactions,
                                 WithdrawalRepository withdrawals,
                                  OrganizerFinanceBalanceRepository balances,
                                  JournalService journal,
                                  PaymentSettingsRepository settings,
                                  PaymentProviderService providers,
                                  PaymentOutboxRepository outbox,
                                  UserDirectoryClient users,
                                  TransactionOperations tx,
                                  ObjectMapper json,
                                  EscrowService escrow) {
        this.authorizations = authorizations;
        this.transactions = transactions;
        this.withdrawals = withdrawals;
        this.balances = balances;
        this.journal = journal;
        this.settings = settings;
        this.providers = providers;
        this.outbox = outbox;
        this.users = users;
        this.tx = tx;
        this.json = json;
        this.escrow = escrow;
    }

    @Transactional
    public PaymentAuthorizationResponse authorize(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                                  BigDecimal amount, String description, String provider) {
        transactions.findByRegistrationId(registrationId).ifPresent(existing -> {
            if (existing.getAmount().compareTo(amount) != 0
                    || !java.util.Objects.equals(existing.getUserId(), userId)
                    || !java.util.Objects.equals(existing.getEventId(), eventId)
                    || !java.util.Objects.equals(existing.getOrganizerId(), organizerId))
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.CONFLICT, "Payment authorization payload mismatch");
        });
        PaymentAuthorization result = providers.authorize(provider, registrationId, userId, eventId, organizerId, amount, description);
        // providers.authorize threw above unless this named a real gateway, so the row records the gateway
        // that actually handled the payment. A null here would have to be invented into a name, which would
        // put a gateway in the reconciliation record for money that moved somewhere else.
        authorizations.upsert(UUID.randomUUID(), registrationId, userId, eventId, amount,
                provider, result.status(), result.paymentUrl(), result.message(), result.paymentId());
        if (userId != null) {
            if (organizerId != null) {
                balances.initializeForFirstSale(organizerId);
                if (!balances.existsById(organizerId))
                    throw new org.springframework.web.server.ResponseStatusException(
                            org.springframework.http.HttpStatus.CONFLICT,
                            "Organizer balance is missing; reconciliation is required");
            }
            transactions.savePending(UUID.randomUUID(), userId, organizerId, eventId, registrationId, amount, description);
        }
        return new PaymentAuthorizationResponse(result.paymentId(), result.status(), result.paymentUrl(), result.message());
    }

    /**
     * Called only by {@link PaymentWebhookService}, after a gateway signature has been verified. It is
     * deliberately not mapped to an HTTP route: a client must never be able to settle its own booking.
     */
    @Transactional
    public void capture(UUID registrationId) {
        PendingTransaction pending = transactions.findPending(registrationId);
        if (pending == null && !transactions.existsByRegistrationIdAndStatusAndType(registrationId, "SUCCESS", "TICKET_SALE"))
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT, "Payment has not been authorized");
        if (transactions.capture(registrationId) == 1 && pending != null && pending.organizerId() != null) {
            // The ledger moves first: it is the authority, and the projection below only mirrors it.
            // The credit is the escrow liability, not the payable: the money has arrived but it is not the
            // organizer's yet, and only an admin release can turn a hold into a withdrawable balance.
            UUID entry = journal.postEntry("CAPTURE", "REGISTRATION", registrationId, "capture:" + registrationId,
                    "Ticket sale captured for registration " + registrationId,
                    List.of(
                            Posting.debit(LedgerAccount.CASH_AT_PROVIDER, pending.organizerId(), pending.amount()),
                            Posting.credit(LedgerAccount.ESCROW_LIABILITY, pending.organizerId(), pending.amount())));
            escrow.hold(registrationId, pending.organizerId(), pending.amount(), entry);
            // total_revenue counts what the platform has taken in; available_balance stays where it was
            // until the release moves the money, which is exactly what the hold is for.
            balances.recordRevenue(pending.organizerId(), pending.amount());
        }
    }

    @Transactional(readOnly = true)
    public FinanceOverviewResponse overview(UUID organizerId) {
        Optional<OrganizerFinanceBalance> balance = balances.findByOrganizer(organizerId);
        BigDecimal total = balance.map(OrganizerFinanceBalance::getTotalRevenue).orElse(BigDecimal.ZERO.setScale(2));
        BigDecimal fee = transactions.successfulAmount(organizerId, "PLATFORM_FEE");
        BigDecimal refund = transactions.successfulAmount(organizerId, "REFUND");
        BigDecimal net = total.subtract(fee).subtract(refund);
        BigDecimal pending = withdrawals.pendingAmount(organizerId);
        BigDecimal available = journal.organizerPayable(organizerId);
        return new FinanceOverviewResponse(total, fee, refund, net, available, pending);
    }

    @Transactional(readOnly = true)
    public List<TransactionResponse> transactions(UUID organizerId) { return transactions.findByOrganizer(organizerId); }
    @Transactional(readOnly = true)
    public List<TransactionResponse> allTransactions() { return transactions.findAllResponses(); }

    @Transactional
    public WithdrawalResponse createWithdrawal(UUID organizerId, CreateWithdrawalRequest request) {
        FinanceOverviewResponse overview = overview(organizerId);
        if (request.getAmount().compareTo(overview.getAvailableBalance()) > 0)
            throw new IllegalArgumentException("Insufficient balance. Available: " + overview.getAvailableBalance() + ", requested: " + request.getAmount());
        UUID id = UUID.randomUUID();
        if (balances.decrementIfSufficient(organizerId, request.getAmount()).isEmpty())
            throw new IllegalArgumentException("Insufficient balance or missing balance projection; reconciliation is required");
        // The projection update above also takes the row lock that serialises two concurrent requests,
        // so the ledger below posts money the projection has already reserved.
        journal.post("WITHDRAWAL_REQUESTED", "WITHDRAWAL", id, "withdrawal:" + id,
                "Withdrawal requested by the organizer",
                List.of(
                        Posting.debit(LedgerAccount.ORGANIZER_PAYABLE, organizerId, request.getAmount()),
                        Posting.credit(LedgerAccount.PAYOUT_CLEARING, organizerId, request.getAmount())));
        withdrawals.save(id, organizerId, request.getAmount(), request.getBankAccount(), request.getBankName(), request.getAccountOwner());
        return withdrawals.findResponseById(id).orElseThrow();
    }

    @Transactional(readOnly = true)
    public List<WithdrawalResponse> withdrawals(UUID organizerId) { return withdrawals.findByOrganizer(organizerId); }
    @Transactional(readOnly = true)
    public List<WithdrawalResponse> allWithdrawals() { return withdrawals.findAllResponses(); }

    /**
     * The user-service lookup deliberately runs before the transaction opens: it is a blocking HTTP
     * call, and doing it inside held a pooled database connection for the whole round trip. The
     * projection update and the outbox event stay atomic inside the template.
     */
    public WithdrawalResponse processWithdrawal(UUID withdrawalId, UUID processorId, String requestedStatus,
                                                String adminNote) {
        String status = requestedStatus == null ? "" : requestedStatus.trim().toUpperCase();
        if (!Set.of("COMPLETED", "REJECTED").contains(status)) {
            throw new IllegalArgumentException("Withdrawal status must be COMPLETED or REJECTED");
        }
        var withdrawal = withdrawals.findSnapshotById(withdrawalId)
                .orElseThrow(() -> new IllegalArgumentException("Withdrawal not found: " + withdrawalId));
        if (!Set.of("PENDING", "PROCESSING").contains(withdrawal.status())) {
            throw new IllegalStateException("Withdrawal was already processed: " + withdrawalId);
        }
        String organizerEmail = users.email(withdrawal.organizerId());
        String note = adminNote == null ? "" : adminNote.trim();
        return tx.execute(ignored -> complete(withdrawal, organizerEmail, processorId, status, note));
    }

    private WithdrawalResponse complete(WithdrawalRepository.WithdrawalSnapshot withdrawal, String organizerEmail,
                                        UUID processorId, String status, String note) {
        UUID withdrawalId = withdrawal.id();
        if (!withdrawals.process(withdrawalId, processorId, status, note)) {
            throw new IllegalStateException("Withdrawal was concurrently processed: " + withdrawalId);
        }
        if ("REJECTED".equals(status)) {
            journal.post("WITHDRAWAL_REJECTED", "WITHDRAWAL", withdrawalId, "withdrawal-rejected:" + withdrawalId,
                    "Withdrawal rejected; the money returns to what the organizer can withdraw",
                    List.of(
                            Posting.debit(LedgerAccount.PAYOUT_CLEARING, withdrawal.organizerId(), withdrawal.amount()),
                            Posting.credit(LedgerAccount.ORGANIZER_PAYABLE, withdrawal.organizerId(), withdrawal.amount())));
            balances.restoreAvailable(withdrawal.organizerId(), withdrawal.amount());
        } else {
            journal.post("WITHDRAWAL_PAID", "WITHDRAWAL", withdrawalId, "withdrawal-paid:" + withdrawalId,
                    "Withdrawal settled; the cash has left the provider account",
                    List.of(
                            Posting.debit(LedgerAccount.PAYOUT_CLEARING, withdrawal.organizerId(), withdrawal.amount()),
                            Posting.credit(LedgerAccount.CASH_AT_PROVIDER, withdrawal.organizerId(), withdrawal.amount())));
        }

        UUID eventId = UUID.nameUUIDFromBytes(
                ("withdrawal-processed:" + withdrawalId).getBytes(StandardCharsets.UTF_8));
        var payload = new KafkaEventEnvelope<>(
                eventId,
                "withdrawal.processed",
                "v1",
                Instant.now().toString(),
                "payment-service",
                withdrawalId.toString(),
                withdrawalId,
                new WithdrawalProcessedEvent(
                        withdrawalId,
                        withdrawal.organizerId(),
                        organizerEmail,
                        withdrawal.amount(),
                        withdrawal.bankName(),
                        withdrawal.bankAccount(),
                        withdrawal.accountOwner(),
                        status,
                        note));
        outbox.append(eventId, "withdrawal.processed", withdrawalId, toJson(payload));
        return withdrawals.findResponseById(withdrawalId).orElseThrow();
    }

    @Transactional(readOnly = true)
    public Map<String, Object> metrics(UUID organizerId, String groupBy) {
        return Map.of("organizerId", organizerId, "groupBy", groupBy == null ? "month" : groupBy,
                "revenue", transactions.metrics(organizerId, groupBy, false));
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> revenueMetrics(UUID organizerId, String groupBy) {
        return transactions.metrics(organizerId, groupBy, true);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> adminOverview() {
        return Map.of("totalRevenue", transactions.successfulAmount("TICKET_SALE"),
                "platformFee", transactions.successfulAmount("PLATFORM_FEE"),
                "pendingWithdrawals", withdrawals.pendingAmount(),
                "transactionCount", transactions.count());
    }

    @Transactional(readOnly = true)
    public Map<String, String> paymentSettings() { return settings.findPaymentOwned(); }

    @Transactional
    public Map<String, String> updatePaymentSettings(Map<String, String> requested) {
        Set<String> owned = Set.of("finance.currency", "finance.commissionRate", "finance.subscriptionPlan", "api.stripeActive");
        requested.forEach((key, value) -> {
            if (!owned.contains(key)) throw new IllegalArgumentException("Setting is not owned by Payment: " + key);
            settings.saveSetting(key, value);
        });
        return paymentSettings();
    }

    private String toJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize withdrawal event", e);
        }
    }

}
