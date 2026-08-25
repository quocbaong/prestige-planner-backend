package com.prestigeplanner.payment.service;

import com.prestigeplanner.payment.dto.request.CreateWithdrawalRequest;
import com.prestigeplanner.payment.dto.response.FinanceOverviewResponse;
import com.prestigeplanner.payment.dto.response.PaymentAuthorizationResponse;
import com.prestigeplanner.payment.dto.response.TransactionResponse;
import com.prestigeplanner.payment.dto.response.WithdrawalResponse;
import com.prestigeplanner.payment.provider.PaymentAuthorization;
import com.prestigeplanner.payment.provider.PaymentProviderService;
import com.prestigeplanner.payment.entity.PendingTransaction;
import com.prestigeplanner.payment.entity.OrganizerFinanceBalance;
import com.prestigeplanner.payment.repository.OrganizerFinanceBalanceRepository;
import com.prestigeplanner.payment.repository.PaymentAuthorizationRepository;
import com.prestigeplanner.payment.repository.PaymentSettingsRepository;
import com.prestigeplanner.payment.repository.PaymentTransactionRepository;
import com.prestigeplanner.payment.repository.WithdrawalRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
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
    private final PaymentSettingsRepository settings;
    private final PaymentProviderService providers;

    public PaymentFinanceService(PaymentAuthorizationRepository authorizations,
                                 PaymentTransactionRepository transactions,
                                 WithdrawalRepository withdrawals,
                                 OrganizerFinanceBalanceRepository balances,
                                 PaymentSettingsRepository settings,
                                 PaymentProviderService providers) {
        this.authorizations = authorizations;
        this.transactions = transactions;
        this.withdrawals = withdrawals;
        this.balances = balances;
        this.settings = settings;
        this.providers = providers;
    }

    @Transactional
    public PaymentAuthorizationResponse authorize(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                                  BigDecimal amount, String description, String provider) {
        PaymentAuthorization result = providers.authorize(provider, registrationId, userId, eventId, organizerId, amount, description);
        authorizations.save(UUID.randomUUID(), registrationId, userId, eventId, amount,
                provider == null ? "MOCK" : provider, result.status(), result.paymentUrl(), result.message());
        if (userId != null) {
            transactions.savePending(UUID.randomUUID(), userId, organizerId, eventId, registrationId, amount, description);
        }
        return new PaymentAuthorizationResponse(result.paymentId(), result.status(), result.paymentUrl(), result.message());
    }

    @Transactional
    public void capture(UUID registrationId) {
        PendingTransaction pending = transactions.findPending(registrationId);
        if (transactions.capture(registrationId) == 1 && pending != null && pending.organizerId() != null) {
            balances.increment(pending.organizerId(), pending.amount());
        }
    }

    @Transactional(readOnly = true)
    public FinanceOverviewResponse overview(UUID organizerId) {
        Optional<OrganizerFinanceBalance> balance = balances.findByOrganizer(organizerId);
        BigDecimal total = balance.map(OrganizerFinanceBalance::totalRevenue).orElse(BigDecimal.ZERO.setScale(2));
        BigDecimal fee = transactions.successfulAmount(organizerId, "PLATFORM_FEE");
        BigDecimal refund = transactions.successfulAmount(organizerId, "REFUND");
        BigDecimal net = total.subtract(fee).subtract(refund);
        BigDecimal pending = withdrawals.pendingAmount(organizerId);
        BigDecimal available = balance.map(OrganizerFinanceBalance::availableBalance).orElse(net.subtract(pending));
        return new FinanceOverviewResponse(total, fee, refund, net, available, pending);
    }

    @Transactional(readOnly = true)
    public List<TransactionResponse> transactions(UUID organizerId) { return transactions.findByOrganizer(organizerId); }
    @Transactional(readOnly = true)
    public List<TransactionResponse> allTransactions() { return transactions.findAll(); }

    @Transactional
    public WithdrawalResponse createWithdrawal(UUID organizerId, CreateWithdrawalRequest request) {
        FinanceOverviewResponse overview = overview(organizerId);
        if (request.getAmount().compareTo(overview.getAvailableBalance()) > 0)
            throw new IllegalArgumentException("Insufficient balance. Available: " + overview.getAvailableBalance() + ", requested: " + request.getAmount());
        UUID id = UUID.randomUUID();
        if (balances.decrementIfSufficient(organizerId, request.getAmount()).isEmpty())
            throw new IllegalArgumentException("Insufficient balance or missing balance projection; reconciliation is required");
        withdrawals.save(id, organizerId, request.getAmount(), request.getBankAccount(), request.getBankName(), request.getAccountOwner());
        return withdrawals.findById(id).orElseThrow();
    }

    @Transactional(readOnly = true)
    public List<WithdrawalResponse> withdrawals(UUID organizerId) { return withdrawals.findByOrganizer(organizerId); }
    @Transactional(readOnly = true)
    public List<WithdrawalResponse> allWithdrawals() { return withdrawals.findAll(); }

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
            settings.save(key, value);
        });
        return paymentSettings();
    }

}
