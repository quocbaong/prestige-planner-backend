package com.prestigeplanner.payment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.payment.client.UserDirectoryClient;
import com.prestigeplanner.payment.dto.request.CreateWithdrawalRequest;
import com.prestigeplanner.payment.dto.response.FinanceOverviewResponse;
import com.prestigeplanner.payment.dto.response.PaymentAuthorizationResponse;
import com.prestigeplanner.payment.dto.response.PaymentCancellationResponse;
import com.prestigeplanner.payment.dto.response.TransactionResponse;
import com.prestigeplanner.payment.dto.response.WithdrawalResponse;
import com.prestigeplanner.payment.kafka.event.KafkaEventEnvelope;
import com.prestigeplanner.payment.kafka.event.WithdrawalProcessedEvent;
import com.prestigeplanner.payment.provider.PaymentAuthorization;
import com.prestigeplanner.payment.provider.PaymentProvider;
import com.prestigeplanner.payment.provider.PaymentContext;
import com.prestigeplanner.payment.provider.PaymentProviderService;
import com.prestigeplanner.payment.provider.PaymentProvider.Snapshot;
import com.prestigeplanner.payment.entity.LedgerAccount;
import com.prestigeplanner.payment.entity.PendingTransaction;
import com.prestigeplanner.payment.entity.OrganizerFinanceBalance;
import com.prestigeplanner.payment.repository.OrganizerFinanceBalanceRepository;
import com.prestigeplanner.payment.repository.PaymentAuthorizationRepository;
import com.prestigeplanner.payment.repository.PaymentSettingsRepository;
import com.prestigeplanner.payment.repository.PaymentTransactionRepository;
import com.prestigeplanner.payment.repository.PaymentOutboxRepository;
import com.prestigeplanner.payment.repository.WithdrawalRepository;
import com.prestigeplanner.payment.repository.BookingSettlementRepository;
import com.prestigeplanner.payment.repository.VendorFinanceBalanceRepository;
import com.prestigeplanner.payment.service.JournalService.Posting;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.server.ResponseStatusException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class PaymentFinanceService {
    private static final Logger log = LoggerFactory.getLogger(PaymentFinanceService.class);
    private static final int MAX_ORDER_CODE_ATTEMPTS = 5;
    /** A concurrent retry waits this long for the first request to publish the link URL. */
    private static final Duration LINK_CREATION_WAIT = Duration.ofSeconds(3);
    private static final long LINK_CREATION_POLL_MILLIS = 100;
    /** After this long, a row with no URL is treated as a crashed creation, not an in-flight one. */
    private static final Duration LINK_CREATION_GRACE = Duration.ofMinutes(2);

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
    private final PaymentLinkTransactions linkTx;
    private final BookingSettlementRepository settlements;
    private final VendorFinanceBalanceRepository vendorBalances;

    /** The test seam keeps its old signature and builds the same transaction helper around the mocks. */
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
        this(authorizations, transactions, withdrawals, balances, journal, settings, providers, outbox, users,
                tx, json, escrow, new PaymentLinkTransactions(authorizations, transactions, balances));
    }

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
                                 EscrowService escrow,
                                 PaymentLinkTransactions linkTx) {
        this(authorizations, transactions, withdrawals, balances, journal, settings, providers, outbox, users,
                tx, json, escrow, linkTx, null, null);
    }

    @Autowired
    public PaymentFinanceService(PaymentAuthorizationRepository authorizations, PaymentTransactionRepository transactions,
            WithdrawalRepository withdrawals, OrganizerFinanceBalanceRepository balances, JournalService journal,
            PaymentSettingsRepository settings, PaymentProviderService providers, PaymentOutboxRepository outbox,
            UserDirectoryClient users, TransactionOperations tx, ObjectMapper json, EscrowService escrow,
            PaymentLinkTransactions linkTx,
            BookingSettlementRepository settlements,
            VendorFinanceBalanceRepository vendorBalances) {
        this.settlements = settlements;
        this.vendorBalances = vendorBalances;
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
        this.linkTx = linkTx;
    }

    /**
     * The orchestration is deliberately not one transaction: the local intent is committed before the
     * gateway call, and the gateway answer is committed afterwards. The gateway is never asked to create a
     * payable link that has no committed row a webhook can map back to.
     */
    public PaymentAuthorizationResponse authorize(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                                  BigDecimal amount, String description, String provider) {
        return authorize(registrationId, userId, eventId, organizerId, amount, description, provider, PaymentContext.TICKET);
    }

    public PaymentAuthorizationResponse authorize(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                                  BigDecimal amount, String description, String provider, PaymentContext context) {
        // transactions.user_id is NOT NULL, so an authorisation without a user can never be settled: the
        // webhook has a paid gateway reference but nothing to post it against. Refuse at the door instead
        // of writing a row that is unpayable by construction.
        if (userId == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A payment authorization requires a user");
        transactions.findByRegistrationId(registrationId).ifPresent(existing -> {
            if (existing.getAmount().compareTo(amount) != 0
                    || !java.util.Objects.equals(existing.getUserId(), userId)
                    || !java.util.Objects.equals(existing.getEventId(), eventId)
                    || !java.util.Objects.equals(existing.getOrganizerId(), organizerId))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Payment authorization payload mismatch");
        });
        Optional<com.prestigeplanner.payment.entity.PaymentAuthorization> existing =
                linkTx.findExisting(registrationId);
        if (existing.isPresent()) {
            var row = existing.get();
            if (!java.util.Objects.equals((row.getPurpose() == null ? "TICKET_ORDER" : row.getPurpose()), context.purpose())
                    || !java.util.Objects.equals((row.getPayeeType() == null ? "ORGANIZER" : row.getPayeeType()), context.payeeType())
                    || !java.util.Objects.equals(row.getVendorId(), context.vendorId())
                    || !java.util.Objects.equals(row.getBookingId(), context.bookingId())
                    || !java.util.Objects.equals(row.getPaymentKind(), context.paymentKind()))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Th\u00f4ng tin thanh to\u00e1n kh\u00f4ng kh\u1edbp");
            return existingLinkOrReplacement(existing.get(), registrationId, userId, eventId, organizerId,
                    amount, description, provider, context);
        }
        return mintLink(registrationId, userId, eventId, organizerId, amount, description, provider, context);
    }

    /**
     * Closes the payment link for a registration that is no longer payable.
     *
     * <p>Cancellation has to happen at the gateway, not only in this database: PayOS keeps accepting a
     * link until it expires, so an order cancelled here but still live there is a way to pay for a
     * booking that no longer exists. The link is inspected first so a payment that already arrived is
     * reported instead of being overwritten with {@code CANCELLED}; the caller can then refund it.
     *
     * <p>The operation is idempotent. A missing authorisation, an already-cancelled link and a link the
     * gateway no longer knows all mean the same thing to the caller: there is nothing left to pay.
     */
    @Transactional
    public PaymentCancellationResponse cancel(UUID registrationId, String reason) {
        Optional<com.prestigeplanner.payment.entity.PaymentAuthorization> found =
                authorizations.findByRegistrationIdForUpdate(registrationId);
        if (found.isEmpty()) return cancellation("NO_PAYMENT", "There is no payment to cancel");

        com.prestigeplanner.payment.entity.PaymentAuthorization row = found.get();
        if ("SUCCEEDED".equals(row.getStatus()))
            return cancellation("PAID", "Payment already completed");
        if ("AMOUNT_MISMATCH".equals(row.getStatus()))
            return cancellation("AMOUNT_MISMATCH", "Payment amount needs manual review");
        if ("NEEDS_REVIEW".equals(row.getStatus()))
            return cancellation("NEEDS_REVIEW", "Payment needs manual review");
        if ("CANCELLED".equals(row.getStatus()))
            return cancellation("CANCELLED", "Payment link already cancelled");

        String orderCode = row.getProviderOrderCode();
        if (orderCode == null || orderCode.isBlank()) {
            authorizations.markStatusIfPending(registrationId, "CANCELLED");
            return cancellation("CANCELLED", "Payment link cancelled");
        }

        PaymentProvider provider;
        try {
            provider = providers.require(row.getProvider());
        } catch (RuntimeException failure) {
            log.warn("Cannot cancel payment {}: provider {} is not available", orderCode, row.getProvider(), failure);
            return cancellation("CANCEL_FAILED", "Payment provider is not available");
        }

        Snapshot snapshot;
        try {
            snapshot = provider.inspect(orderCode).orElse(null);
        } catch (RuntimeException failure) {
            log.warn("Cannot cancel payment {}: the provider could not be asked", orderCode, failure);
            return cancellation("CANCEL_FAILED", "Payment provider could not be asked");
        }

        if (snapshot == null) {
            // The gateway no longer knows the link, so it cannot take money any more.
            authorizations.markStatusIfPending(registrationId, "CANCELLED");
            return cancellation("CANCELLED", "Payment link no longer exists");
        }
        if (Snapshot.PAID.equals(snapshot.state())) return paidForCancellation(registrationId);
        if (Snapshot.CANCELLED.equals(snapshot.state())
                || Snapshot.EXPIRED.equals(snapshot.state())
                || Snapshot.FAILED.equals(snapshot.state())) {
            authorizations.markStatusIfPending(registrationId, "CANCELLED");
            return cancellation("CANCELLED", "Payment link is no longer payable");
        }

        try {
            provider.cancel(orderCode, reason);
        } catch (RuntimeException failure) {
            // The payment may have arrived between inspect and cancel. Asking once more is cheap and
            // lets the caller record a refund instead of believing a live link was closed.
            try {
                Snapshot after = provider.inspect(orderCode).orElse(null);
                if (after != null && Snapshot.PAID.equals(after.state()))
                    return paidForCancellation(registrationId);
            } catch (RuntimeException ignored) {
                // Keep the cancellation failure; the link's own expiry is the fallback.
            }
            log.warn("Could not cancel payment {} for registration {}", orderCode, registrationId, failure);
            return cancellation("CANCEL_FAILED", "Payment link could not be cancelled");
        }

        int changed = authorizations.markStatusIfPending(registrationId, "CANCELLED");
        if (changed == 0) {
            // A webhook may have settled the row while the gateway call was in flight.
            Optional<com.prestigeplanner.payment.entity.PaymentAuthorization> after =
                    authorizations.findByRegistrationId(registrationId);
            if (after.isPresent() && "SUCCEEDED".equals(after.get().getStatus()))
                return cancellation("PAID", "Payment already completed");
        }
        return cancellation("CANCELLED", "Payment link cancelled");
    }

    private PaymentCancellationResponse paidForCancellation(UUID registrationId) {
        if (!hasTransaction(registrationId)) {
            // The gateway has the money but there is no row to post it against. This is the orphan case
            // the webhook also flags: make it terminal here so the reconciliation job stops asking.
            authorizations.markStatusIfPending(registrationId, "NEEDS_REVIEW");
            return cancellation("NEEDS_REVIEW", "Payment needs manual review");
        }
        return cancellation("PAID", "Payment already completed");
    }

    private static PaymentCancellationResponse cancellation(String status, String message) {
        return new PaymentCancellationResponse(status, message);
    }

    /**
     * A retry of the same registration must reach a payment link the payer can actually use.
     *
     * <p>The gateway is the only one that can answer whether the stored link is still payable, and the
     * answer decides everything: a live link is handed back untouched; a paid one is reported as paid
     * rather than replaced, because a second link for money already taken is a second payment; and a dead
     * one is replaced under a new order code, because the gateway keeps its order codes even after a link
     * expires and will refuse to reuse one.
     */
    private PaymentAuthorizationResponse existingLinkOrReplacement(
            com.prestigeplanner.payment.entity.PaymentAuthorization row,
            UUID registrationId, UUID userId, UUID eventId, UUID organizerId, BigDecimal amount,
            String description, String provider, PaymentContext context) {
        // A row that already settled the money is not given another link, whatever the caller is retrying:
        // the payment is done, and the callback/reconciliation is what still has to catch up.
        if ("SUCCEEDED".equals(row.getStatus())) return paid(row, "SUCCEEDED");
        if ("AMOUNT_MISMATCH".equals(row.getStatus())) return paid(row, "PAID");
        // The gateway said it took the money but there was no transaction row to post it against. Handing
        // out another link here would invite a second payment; only a person can resolve the receipt.
        if ("NEEDS_REVIEW".equals(row.getStatus())) return paid(row, "NEEDS_REVIEW");

        boolean creating = "PENDING".equals(row.getStatus()) && isBlank(row.getPaymentUrl());
        boolean staleCreating = creating && isStaleCreation(row);
        if (creating && !staleCreating) {
            // A concurrent retry may have found the committed intent while the first request is still
            // waiting for PayOS. Wait briefly for that request to publish the URL; never create a second
            // link just because the URL update has not committed yet.
            com.prestigeplanner.payment.entity.PaymentAuthorization latest =
                    awaitCompletedLink(registrationId, row);
            if (!isBlank(latest.getPaymentUrl())) return response(latest);
            if (!"PENDING".equals(latest.getStatus()))
                return existingLinkOrReplacement(latest, registrationId, userId, eventId, organizerId,
                        amount, description, provider, context);
            return new PaymentAuthorizationResponse(latest.getProviderOrderCode(), "PENDING", null,
                    "Payment link is being created; retry shortly");
        }
        if (staleCreating) {
            // The process died between committing the intent and recording the URL. The link may exist
            // but its URL was never delivered, so a retry has to close it and ask for a replacement.
            authorizations.markStatus(registrationId, "FAILED");
            row.setStatus("FAILED");
        }

        boolean sameGateway = provider != null && provider.equalsIgnoreCase(row.getProvider());
        if (sameGateway && row.getProviderOrderCode() != null && !row.getProviderOrderCode().isBlank()) {
            PaymentProvider gateway = providers.require(provider);
            Snapshot snapshot = gateway.inspect(row.getProviderOrderCode()).orElse(null);
            if (snapshot != null) {
                if (Snapshot.PAID.equals(snapshot.state())) {
                    // The gateway has the money. Minting a second link now would invite a second payment;
                    // returning a paid response lets the webhook or the reconciliation job settle it.
                    settlePaidOnInspect(row, snapshot);
                    return paid(row, "PAID");
                }
                if (Snapshot.PENDING.equals(snapshot.state()) && !staleCreating) {
                    // The gateway still honours this link, even if the local status lags behind it (a job
                    // that closed the row a moment before the payer paid). Trust the gateway and repair
                    // the row rather than minting a second link.
                    if (!"PENDING".equals(row.getStatus())) {
                        authorizations.markStatus(registrationId, "PENDING");
                        row.setStatus("PENDING");
                    }
                    return response(row);
                }
                if (Snapshot.PENDING.equals(snapshot.state())) {
                    // The URL was lost with the crashed request. Close the old link before minting a
                    // replacement; otherwise both links could be paid for one registration.
                    try {
                        gateway.cancel(row.getProviderOrderCode(), "Payment link URL was not delivered");
                    } catch (RuntimeException failure) {
                        log.warn("Could not close stale payment link {} for registration {}",
                                row.getProviderOrderCode(), registrationId, failure);
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "Could not close the previous payment link; retry shortly");
                    }
                }
            }
            // The gateway says the link is expired, cancelled, failed or unknown. Its order code is still
            // taken, so the replacement has to be derived from the code being abandoned.
            return replaceLink(gateway, provider, row.getProviderOrderCode(), true, registrationId,
                    userId, eventId, organizerId, amount, description, context);
        }
        // A row minted by another gateway is not ours to inspect or replace; the caller asked for this
        // provider, so this registration gets a link from it.
        return replaceLink(providers.require(provider), provider, null, false, registrationId,
                userId, eventId, organizerId, amount, description, context);
    }

    /**
     * Whether there is anything for {@link #capture} to move. An authorisation without this is a payment
     * the webhook cannot post, because the transaction table is where the money is recorded and it requires
     * a user that older authorisations did not always have.
     */
    @Transactional(readOnly = true)
    public boolean hasTransaction(UUID registrationId) {
        return transactions.findPending(registrationId) != null
                || transactions.hasSuccessfulPayment(registrationId);
    }

    private PaymentAuthorizationResponse mintLink(UUID registrationId, UUID userId, UUID eventId,
                                                  UUID organizerId, BigDecimal amount, String description,
                                                  String provider, PaymentContext context) {
        PaymentProvider gateway = providers.require(provider);
        for (int attempt = 0; attempt < MAX_ORDER_CODE_ATTEMPTS; attempt++) {
            // Commit the local identity before the gateway call. The code is deterministic, so a webhook
            // carrying it can always find this row even if the later URL update is the thing that fails.
            String orderCode = gateway.prepareOrderCode(registrationId, null, attempt);
            PaymentLinkTransactions.ReserveResult reservation = context.isBooking()
                    ? linkTx.createIntent(registrationId, userId, eventId, organizerId, amount, description, provider, orderCode, context)
                    : linkTx.createIntent(registrationId, userId, eventId, organizerId, amount, description, provider, orderCode);
            if (reservation == PaymentLinkTransactions.ReserveResult.CODE_TAKEN) continue;
            if (reservation == PaymentLinkTransactions.ReserveResult.EXISTS) {
                com.prestigeplanner.payment.entity.PaymentAuthorization existing =
                        authorizations.findByRegistrationId(registrationId).orElseThrow(() ->
                                new ResponseStatusException(HttpStatus.CONFLICT,
                                        "Payment intent changed while it was being created"));
                return existingLinkOrReplacement(existing, registrationId, userId, eventId, organizerId,
                        amount, description, provider, context);
            }
            try {
                PaymentAuthorization result = context.isBooking()
                        ? gateway.authorize(registrationId, userId, eventId, organizerId, amount, description, orderCode, context)
                        : providers.authorize(provider, registrationId, userId, eventId, organizerId, amount, description, orderCode);
                return complete(result, registrationId, userId, eventId, amount, provider);
            } catch (RuntimeException failure) {
                // The intent is already committed. Leave it PENDING so the webhook can still map a link
                // that PayOS created before the response failed; reconciliation/retry will close it.
                log.warn("Gateway did not create payment link {} for registration {}; intent kept for recovery",
                        orderCode, registrationId, failure);
                throw failure;
            }
        }
        throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Could not allocate a unique payment order code");
    }

    private PaymentAuthorizationResponse replaceLink(PaymentProvider gateway, String provider,
                                                     String abandonedOrderCode, boolean sameGateway,
                                                     UUID registrationId, UUID userId, UUID eventId,
                                                     UUID organizerId, BigDecimal amount, String description, PaymentContext context) {
        for (int attempt = 0; attempt < MAX_ORDER_CODE_ATTEMPTS; attempt++) {
            String replacementCode = gateway.prepareOrderCode(registrationId,
                    sameGateway ? abandonedOrderCode : null, attempt);
            PaymentLinkTransactions.ReserveResult reservation = context.isBooking()
                    ? linkTx.replaceIntent(registrationId, userId, eventId, organizerId, amount, description, provider, replacementCode, context)
                    : linkTx.replaceIntent(registrationId, userId, eventId, organizerId, amount, description, provider, replacementCode);
            if (reservation == PaymentLinkTransactions.ReserveResult.CODE_TAKEN) continue;
            if (reservation == PaymentLinkTransactions.ReserveResult.EXISTS) {
                com.prestigeplanner.payment.entity.PaymentAuthorization existing =
                        authorizations.findByRegistrationId(registrationId).orElseThrow(() ->
                                new ResponseStatusException(HttpStatus.CONFLICT,
                                        "Payment settled while its link was being replaced"));
                return existingLinkOrReplacement(existing, registrationId, userId, eventId, organizerId,
                        amount, description, provider, context);
            }
            PaymentAuthorization replacement = context.isBooking()
                    ? (sameGateway
                        ? gateway.replace(registrationId, userId, eventId, organizerId, amount, description, abandonedOrderCode, replacementCode, context)
                        : gateway.authorize(registrationId, userId, eventId, organizerId, amount, description, replacementCode, context))
                    : sameGateway
                    ? gateway.replace(registrationId, userId, eventId, organizerId, amount, description,
                            abandonedOrderCode, replacementCode)
                    : providers.authorize(provider, registrationId, userId, eventId, organizerId, amount,
                            description, replacementCode);
            return complete(replacement, registrationId, userId, eventId, amount, provider);
        }
        throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Could not allocate a unique payment order code");
    }

    private PaymentAuthorizationResponse complete(PaymentAuthorization result, UUID registrationId, UUID userId,
                                                  UUID eventId, BigDecimal amount, String provider) {
        // The row already exists; this fills in the URL and the gateway's final status. A webhook may have
        // settled it while the gateway call was in flight, so the update refuses to overwrite that verdict.
        int changed = linkTx.complete(registrationId, userId, eventId, amount, provider, result);
        if (changed == 0) {
            Optional<com.prestigeplanner.payment.entity.PaymentAuthorization> current =
                    authorizations.findByRegistrationId(registrationId);
            if (current.isPresent()) return response(current.get());
        }
        return response(result);
    }

    private com.prestigeplanner.payment.entity.PaymentAuthorization awaitCompletedLink(
            UUID registrationId, com.prestigeplanner.payment.entity.PaymentAuthorization fallback) {
        Instant deadline = Instant.now().plus(LINK_CREATION_WAIT);
        com.prestigeplanner.payment.entity.PaymentAuthorization latest = fallback;
        do {
            Optional<com.prestigeplanner.payment.entity.PaymentAuthorization> current =
                    authorizations.findByRegistrationId(registrationId);
            if (current.isPresent()) {
                latest = current.get();
                if (!isBlank(latest.getPaymentUrl()) || !"PENDING".equals(latest.getStatus())) return latest;
            }
            try {
                Thread.sleep(LINK_CREATION_POLL_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        } while (Instant.now().isBefore(deadline));
        return latest;
    }

    private static boolean isStaleCreation(com.prestigeplanner.payment.entity.PaymentAuthorization row) {
        return row.getUpdatedAt() != null
                && row.getUpdatedAt().isBefore(Instant.now().minus(LINK_CREATION_GRACE));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static PaymentAuthorizationResponse response(PaymentAuthorization result) {
        return new PaymentAuthorizationResponse(
                result.paymentId(),
                result.status(),
                result.paymentUrl(),
                result.message(),
                result.qrCode(),
                result.accountNumber(),
                result.accountName(),
                result.bin(),
                result.amount(),
                result.description(),
                result.orderCode(),
                result.expiredAt());
    }

    private static PaymentAuthorizationResponse response(
            com.prestigeplanner.payment.entity.PaymentAuthorization row) {
        Long amount = row.getAmount() == null ? null : row.getAmount().longValueExact();
        Long expiredAt = row.getPaymentExpiresAt() == null ? null : row.getPaymentExpiresAt().getEpochSecond();
        return new PaymentAuthorizationResponse(row.getProviderOrderCode(), row.getStatus(),
                row.getPaymentUrl(), row.getMessage(), row.getQrCode(), row.getAccountNumber(),
                row.getAccountName(), row.getBankBin(), amount, row.getPaymentDescription(),
                parseOrderCode(row.getProviderOrderCode()), expiredAt);
    }

    private static Long parseOrderCode(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private void settlePaidOnInspect(
            com.prestigeplanner.payment.entity.PaymentAuthorization row, Snapshot snapshot) {
        UUID registrationId = row.getRegistrationId();
        BigDecimal paidAmount = snapshot.amountPaid();
        if (paidAmount == null || row.getAmount() == null || paidAmount.compareTo(row.getAmount()) != 0) {
            return;
        }
        tx.executeWithoutResult(ignored -> {
            if (!hasTransaction(registrationId)) return;
            if (!capture(registrationId)) {
                authorizations.markStatus(registrationId, "SUCCEEDED");
                return;
            }
            authorizations.markStatus(registrationId, "SUCCEEDED");
            if ("SERVICE_BOOKING".equals(row.getPurpose())) {
                String type = "marketplace.payment.succeeded";
                UUID eventId = UUID.nameUUIDFromBytes((type + ":" + registrationId).getBytes(StandardCharsets.UTF_8));
                String paidAt = Instant.now().toString();
                var envelope = new KafkaEventEnvelope<>(eventId, type, "v1", paidAt, "payment-service",
                        registrationId.toString(), registrationId, new PaymentWebhookService.BookingPaymentSucceeded(
                        registrationId, row.getBookingId(), row.getPaymentKind(), paidAmount, row.getProvider(), paidAt));
                outbox.append(eventId, type, registrationId, toJson(envelope));
                return;
            }
            String reference = snapshot.settlementReference();
            String providerEventId = (reference != null && !reference.isBlank())
                    ? reference
                    : "reconciled:" + row.getProvider() + ":" + row.getProviderOrderCode();
            UUID eventId = UUID.nameUUIDFromBytes(
                    ("payment-succeeded:" + row.getProvider() + ":" + providerEventId)
                            .getBytes(StandardCharsets.UTF_8));
            String occurredAt = Instant.now().toString();
            var envelope = new KafkaEventEnvelope<>(
                    eventId,
                    "payment.succeeded",
                    "v1",
                    occurredAt,
                    "payment-service",
                    registrationId.toString(),
                    registrationId,
                    new PaymentWebhookService.PaymentSucceededEvent(
                            registrationId, row.getProviderOrderCode(), paidAmount,
                            row.getProvider(), occurredAt));
            outbox.append(eventId, "payment.succeeded", registrationId, toJson(envelope));
        });
    }

    private static PaymentAuthorizationResponse paid(com.prestigeplanner.payment.entity.PaymentAuthorization row,
                                                     String status) {
        String message = switch (status) {
            case "SUCCEEDED" -> "Payment already completed";
            case "NEEDS_REVIEW" -> "Payment needs manual review";
            default -> "Payment received; the booking will be confirmed by the payment callback";
        };
        return new PaymentAuthorizationResponse(row.getProviderOrderCode(), status, null, message);
    }

    /**
     * Called only by {@link PaymentWebhookService} and {@link PaymentReconciliationJob}, after a gateway has
     * vouched for the payment. It is deliberately not mapped to an HTTP route: a client must never be able to
     * settle its own booking.
     *
     * @return true when this call moved the ledger, false when the registration was already settled. The
     *         caller needs that answer to decide whether the tickets still have to be announced: two sources
     *         of payment news (a webhook and the reconciliation job) can both arrive for one payment, and only
     *         one of them may publish {@code payment.succeeded}.
     */
    @Transactional
    public boolean capture(UUID registrationId) {
        PendingTransaction pending = transactions.findPending(registrationId);
        if (pending == null && !transactions.hasSuccessfulPayment(registrationId))
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT, "Payment has not been authorized");
        if (transactions.capture(registrationId) != 1) return false;
        var authorization = authorizations.findByRegistrationId(registrationId).orElse(null);
        if (authorization != null && "SERVICE_BOOKING".equals(authorization.getPurpose())) {
            captureBooking(authorization, pending);
            return true;
        }
        if (pending != null && pending.organizerId() != null) {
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
        return true;
    }

    private void captureBooking(com.prestigeplanner.payment.entity.PaymentAuthorization authorization,
                                PendingTransaction pending) {
        if (pending == null || pending.organizerId() == null || authorization.getVendorId() == null
                || authorization.getBookingId() == null || !"VENDOR".equals(authorization.getPayeeType())
                || !pending.organizerId().equals(authorization.getUserId()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Th\u00f4ng tin thanh to\u00e1n booking kh\u00f4ng h\u1ee3p l\u1ec7");
        UUID registrationId = authorization.getRegistrationId();
        if ("DEPOSIT".equals(authorization.getPaymentKind())) {
            UUID entry = journal.postEntry("CAPTURE", "REGISTRATION", registrationId, "capture:" + registrationId,
                    "Booking deposit " + authorization.getBookingId(), List.of(
                    Posting.debit(LedgerAccount.CASH_AT_PROVIDER, pending.organizerId(), pending.amount()),
                    Posting.credit(LedgerAccount.ESCROW_LIABILITY, pending.organizerId(), pending.amount())));
            if (entry == null) throw new IllegalStateException("Booking deposit already posted");
            escrow.holdBooking(authorization, pending.organizerId(), pending.amount(), entry);
        } else if ("SHORTFALL".equals(authorization.getPaymentKind())) {
            BigDecimal fee = escrow.fee(pending.amount());
            BigDecimal net = pending.amount().subtract(fee);
            if (settlements.markShortfallPaid(authorization.getBookingId(), authorization.getVendorId(),
                    pending.organizerId(), pending.amount(), fee, net) != 1)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Ph\u1ea7n c\u00f2n thi\u1ebfu \u0111\u00e3 thanh to\u00e1n ho\u1eb7c kh\u00f4ng h\u1ee3p l\u1ec7");
            List<Posting> postings = new ArrayList<>();
            postings.add(Posting.debit(LedgerAccount.CASH_AT_PROVIDER, pending.organizerId(), pending.amount()));
            if (fee.signum() > 0) postings.add(Posting.credit(LedgerAccount.PLATFORM_FEE_REVENUE, null, fee));
            if (net.signum() > 0) postings.add(Posting.credit(LedgerAccount.VENDOR_PAYABLE, authorization.getVendorId(), net));
            String key = "booking-shortfall:" + authorization.getBookingId();
            UUID entry = journal.postEntry("CAPTURE", "REGISTRATION", registrationId, key,
                    "Booking shortfall " + authorization.getBookingId(), postings);
            if (entry == null) throw new IllegalStateException("Booking shortfall already posted");
            if (fee.signum() > 0) transactions.insertPlatformFee(
                    UUID.nameUUIDFromBytes((key + ":fee").getBytes(StandardCharsets.UTF_8)),
                    authorization.getUserId(), pending.organizerId(), authorization.getEventId(), fee,
                    "Ph\u00ed n\u1ec1n t\u1ea3ng booking " + authorization.getBookingId(), registrationId.toString());
            vendorBalances.credit(authorization.getVendorId(), pending.amount(), net);
        } else throw new ResponseStatusException(HttpStatus.CONFLICT, "Lo\u1ea1i thanh to\u00e1n booking kh\u00f4ng h\u1ee3p l\u1ec7");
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
        return processWithdrawal(withdrawalId, processorId, requestedStatus, adminNote, null);
    }

    /**
     * The three states a payout passes through, each with its own rule:
     * <ul>
     *   <li>{@code PROCESSING} records who picked the request up and when. No money moves and no event is
     *       published, because the transfer has not happened yet.</li>
     *   <li>{@code COMPLETED} requires {@code PROCESSING} first (a direct call from {@code PENDING} starts
     *       it in the same transaction, so the old one-click flow still works) and records the bank's
     *       reference before the cash leaves {@code PAYOUT_CLEARING}.</li>
     *   <li>{@code REJECTED} returns the money to what the organizer can withdraw, from either state.</li>
     * </ul>
     * The row update runs before the ledger posting in every branch: it is the conditional update that
     * picks a single winner, so a concurrent admin cannot post the same movement twice.
     */
    public WithdrawalResponse processWithdrawal(UUID withdrawalId, UUID processorId, String requestedStatus,
                                                String adminNote, String transferReference) {
        String status = requestedStatus == null ? "" : requestedStatus.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("PROCESSING", "COMPLETED", "REJECTED").contains(status)) {
            throw new IllegalArgumentException("Withdrawal status must be PROCESSING, COMPLETED or REJECTED");
        }
        var withdrawal = withdrawals.findSnapshotById(withdrawalId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Withdrawal not found: " + withdrawalId));
        if (!Set.of("PENDING", "PROCESSING").contains(withdrawal.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Withdrawal was already processed: " + withdrawalId);
        }
        if ("COMPLETED".equals(status) && (transferReference == null || transferReference.isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Transfer reference is required to complete a withdrawal");
        }
        String note = adminNote == null ? "" : adminNote.trim();
        if ("PROCESSING".equals(status)) {
            return tx.execute(ignored -> start(withdrawal, processorId, note));
        }
        String organizerEmail = users.email(withdrawal.organizerId());
        return tx.execute(ignored -> complete(withdrawal, organizerEmail, processorId, status, note,
                transferReference));
    }

    private WithdrawalResponse start(WithdrawalRepository.WithdrawalSnapshot withdrawal, UUID processorId,
                                     String note) {
        if (!"PROCESSING".equals(withdrawal.status())) {
            if (!withdrawals.startProcessing(withdrawal.id(), processorId, note)
                    && !"PROCESSING".equals(currentStatus(withdrawal.id()))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Withdrawal was concurrently processed: " + withdrawal.id());
            }
        }
        // Re-read rather than echo the request: the response carries who started it and when.
        return withdrawals.findResponseById(withdrawal.id()).orElseThrow();
    }

    /** The row's status right now, used to tell "another admin already moved it" from "it is gone". */
    private String currentStatus(UUID withdrawalId) {
        return withdrawals.findSnapshotById(withdrawalId)
                .map(WithdrawalRepository.WithdrawalSnapshot::status).orElse("MISSING");
    }

    private WithdrawalResponse complete(WithdrawalRepository.WithdrawalSnapshot withdrawal, String organizerEmail,
                                        UUID processorId, String status, String note, String transferReference) {
        UUID withdrawalId = withdrawal.id();
        if ("REJECTED".equals(status)) {
            if (!withdrawals.reject(withdrawalId, processorId, note)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Withdrawal was concurrently processed: " + withdrawalId);
            }
            journal.post("WITHDRAWAL_REJECTED", "WITHDRAWAL", withdrawalId, "withdrawal-rejected:" + withdrawalId,
                    "Withdrawal rejected; the money returns to what the organizer can withdraw",
                    List.of(
                            Posting.debit(LedgerAccount.PAYOUT_CLEARING, withdrawal.organizerId(), withdrawal.amount()),
                            Posting.credit("VENDOR".equals(withdrawal.payeeType()) ? LedgerAccount.VENDOR_PAYABLE : LedgerAccount.ORGANIZER_PAYABLE, withdrawal.organizerId(), withdrawal.amount())));
            if ("VENDOR".equals(withdrawal.payeeType())) {
                if (vendorBalances.restoreAvailable(withdrawal.organizerId(), withdrawal.amount()) != 1)
                    throw new IllegalStateException("Thi\u1ebfu s\u1ed1 d\u01b0 nh\u00e0 cung c\u1ea5p, c\u1ea7n \u0111\u1ed1i so\u00e1t");
            } else {
                balances.restoreAvailable(withdrawal.organizerId(), withdrawal.amount());
            }
        } else {
            if (!withdrawals.hasProof(withdrawalId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Transfer proof is required to complete a withdrawal");
            }
            // Completing from PENDING starts the transfer first, in this same transaction, so the row
            // still records who began it and when even if an admin skipped the intermediate call.
            if ("PENDING".equals(withdrawal.status())) {
                if (!withdrawals.startProcessing(withdrawalId, processorId, note)
                        && !"PROCESSING".equals(currentStatus(withdrawalId))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "Withdrawal was concurrently processed: " + withdrawalId);
                }
            }
            String reference = transferReference == null || transferReference.isBlank()
                    ? null : transferReference.trim();
            Instant paidAt = Instant.now();
            if (!withdrawals.complete(withdrawalId, processorId, note, reference, paidAt)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Withdrawal was concurrently processed: " + withdrawalId);
            }
            transactions.insertWithdrawal(withdrawalId, withdrawal.organizerId(), withdrawal.amount(), reference, paidAt);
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
        BigDecimal ticketRevenue = transactions.successfulTicketSaleAmount();
        BigDecimal deposits = transactions.successfulBookingPaymentAmount("BOOKING_DEPOSIT", "DEPOSIT");
        BigDecimal shortfalls = transactions.successfulBookingPaymentAmount("BOOKING_SHORTFALL", "SHORTFALL");
        BigDecimal feeRevenue = transactions.successfulAmount("PLATFORM_FEE");
        BigDecimal pending = withdrawals.pendingAmount();
        BigDecimal heldTickets = escrow == null ? BigDecimal.ZERO : escrow.heldAmount("TICKET_ORDER");
        BigDecimal heldBookings = escrow == null ? BigDecimal.ZERO : escrow.heldAmount("SERVICE_BOOKING");
        long heldTicketCount = escrow == null ? 0L : escrow.heldCount("TICKET_ORDER");
        long heldBookingCount = escrow == null ? 0L : escrow.heldCount("SERVICE_BOOKING");
        BigDecimal commissionRate = escrow == null ? BigDecimal.ZERO : escrow.currentCommissionRate();
        Map<String, Object> summary = new java.util.LinkedHashMap<>();
        summary.put("totalRevenue", ticketRevenue == null ? BigDecimal.ZERO : ticketRevenue);
        summary.put("bookingDepositTotal", deposits);
        summary.put("bookingShortfallTotal", shortfalls);
        summary.put("bookingPaymentVolume", deposits.add(shortfalls));
        summary.put("platformFee", feeRevenue == null ? BigDecimal.ZERO : feeRevenue);
        summary.put("pendingWithdrawals", pending == null ? BigDecimal.ZERO : pending);
        summary.put("heldTicketEscrow", heldTickets == null ? BigDecimal.ZERO : heldTickets);
        summary.put("heldBookingEscrow", heldBookings == null ? BigDecimal.ZERO : heldBookings);
        summary.put("heldTicketCount", heldTicketCount);
        summary.put("heldBookingCount", heldBookingCount);
        summary.put("commissionRate", commissionRate == null ? BigDecimal.ZERO : commissionRate);
        summary.put("transactionCount", transactions.count());
        return summary;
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
