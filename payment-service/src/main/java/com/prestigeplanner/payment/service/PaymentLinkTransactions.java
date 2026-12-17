package com.prestigeplanner.payment.service;

import com.prestigeplanner.payment.entity.PaymentAuthorization;
import com.prestigeplanner.payment.provider.PaymentContext;
import com.prestigeplanner.payment.repository.OrganizerFinanceBalanceRepository;
import com.prestigeplanner.payment.repository.PaymentAuthorizationRepository;
import com.prestigeplanner.payment.repository.PaymentTransactionRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The database half of creating a payment link, in transactions that end before the gateway is called.
 *
 * <p>The original flow reserved the row inside the same transaction that called PayOS. If that transaction
 * failed to commit after PayOS had already created a payable link, the row disappeared and the webhook had
 * no order code to map back to. These methods are deliberately {@code REQUIRES_NEW}: the caller commits the
 * intent first, then talks to the gateway, then commits the URL in a second short transaction.
 *
 * <p>The registration-level advisory lock serialises two retries of the same booking. The order-code lock
 * still prevents two registrations from claiming one code, and the unique index remains the final guard.
 */
@Service
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class PaymentLinkTransactions {
    public static final String CREATING_MESSAGE = "Creating payment link";

    private final PaymentAuthorizationRepository authorizations;
    private final PaymentTransactionRepository transactions;
    private final OrganizerFinanceBalanceRepository balances;

    public PaymentLinkTransactions(PaymentAuthorizationRepository authorizations,
                                   PaymentTransactionRepository transactions,
                                   OrganizerFinanceBalanceRepository balances) {
        this.authorizations = authorizations;
        this.transactions = transactions;
        this.balances = balances;
    }

    /** A short transaction for the initial read; the row lock is not held while the gateway is called. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<PaymentAuthorization> findExisting(UUID registrationId) {
        return authorizations.findByRegistrationIdForUpdate(registrationId);
    }

    /**
     * Commits the local intent before the gateway create. A concurrent retry of the same registration sees
     * the committed row and is sent back through the reuse/replacement path instead of minting a second link.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ReserveResult createIntent(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                      BigDecimal amount, String description, String provider, String orderCode) {
        return createIntent(registrationId, userId, eventId, organizerId, amount, description, provider, orderCode,
                PaymentContext.TICKET);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ReserveResult createIntent(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                      BigDecimal amount, String description, String provider, String orderCode, PaymentContext context) {
        authorizations.lockOrderCode("registration:" + registrationId);
        if (authorizations.findByRegistrationId(registrationId).isPresent()) return ReserveResult.EXISTS;
        if (!orderCodeIsFree(provider, orderCode, registrationId)) return ReserveResult.CODE_TAKEN;
        return writeIntent(registrationId, userId, eventId, organizerId, amount, description, provider,
                orderCode, context) == 0 ? ReserveResult.EXISTS : ReserveResult.RESERVED;
    }

    /**
     * Replaces a dead link's local intent under a new order code. The old row is intentionally updated, so
     * the webhook for the abandoned code still maps to the registration it belonged to.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ReserveResult replaceIntent(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                       BigDecimal amount, String description, String provider, String orderCode) {
        return replaceIntent(registrationId, userId, eventId, organizerId, amount, description, provider, orderCode,
                PaymentContext.TICKET);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ReserveResult replaceIntent(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                       BigDecimal amount, String description, String provider, String orderCode, PaymentContext context) {
        authorizations.lockOrderCode("registration:" + registrationId);
        Optional<PaymentAuthorization> current = authorizations.findByRegistrationId(registrationId);
        if (current.isPresent()) {
            PaymentAuthorization row = current.get();
            if (settled(row.getStatus())) return ReserveResult.EXISTS;
            // Another retry already reserved this exact replacement. Hand it back to the reuse path
            // instead of asking the gateway for the same order code a second time.
            if ("PENDING".equals(row.getStatus()) && provider.equalsIgnoreCase(row.getProvider())
                    && orderCode.equals(row.getProviderOrderCode())) return ReserveResult.EXISTS;
        }
        if (!orderCodeIsFree(provider, orderCode, registrationId)) return ReserveResult.CODE_TAKEN;
        return writeIntent(registrationId, userId, eventId, organizerId, amount, description, provider,
                orderCode, context) == 0 ? ReserveResult.EXISTS : ReserveResult.RESERVED;
    }

    /**
     * Fills in the gateway's answer in a transaction that is separate from both the intent and the network
     * call. The repository update refuses to overwrite a row a webhook has already settled.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int complete(UUID registrationId, UUID userId, UUID eventId, BigDecimal amount, String provider,
                        com.prestigeplanner.payment.provider.PaymentAuthorization result) {
        int changed = authorizations.upsert(UUID.randomUUID(), registrationId, userId, eventId, amount,
                provider, result.status(), result.paymentUrl(), result.message(), result.paymentId());
        if (changed == 1) {
            authorizations.updateLinkInstructions(registrationId, result.qrCode(), result.accountNumber(),
                    result.accountName(), result.bin(), result.description(),
                    result.expiredAt() == null ? null : Instant.ofEpochSecond(result.expiredAt()));
        }
        return changed;
    }

    private boolean orderCodeIsFree(String provider, String orderCode, UUID registrationId) {
        authorizations.lockOrderCode(provider + ":" + orderCode);
        return !authorizations.existsByProviderAndProviderOrderCodeAndRegistrationIdNot(
                provider, orderCode, registrationId);
    }

    private int writeIntent(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                            BigDecimal amount, String description, String provider, String orderCode, PaymentContext context) {
        int written = authorizations.upsert(UUID.randomUUID(), registrationId, userId, eventId, amount,
                provider, "PENDING", null, CREATING_MESSAGE, orderCode);
        if (written == 0) return 0;
        if (context.isBooking()) {
            authorizations.updatePaymentContext(registrationId, context.purpose(), context.payeeType(),
                    context.vendorId(), context.bookingId(), context.paymentKind());
        }
        if (!context.isBooking() && organizerId != null) {
            balances.initializeForFirstSale(organizerId);
            if (!balances.existsById(organizerId))
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.CONFLICT,
                        "Organizer balance is missing; reconciliation is required");
        }
        // authorize rejects a missing user, so every link written here has the row the capture needs.
        transactions.savePending(UUID.randomUUID(), userId, organizerId, eventId, registrationId,
                context.transactionType(), amount, description);
        return written;
    }

    private static boolean settled(String status) {
        return "SUCCEEDED".equals(status) || "AMOUNT_MISMATCH".equals(status) || "NEEDS_REVIEW".equals(status);
    }

    public enum ReserveResult {
        RESERVED,
        EXISTS,
        CODE_TAKEN
    }
}
