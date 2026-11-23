package com.prestigeplanner.payment.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.payment.client.UserDirectoryClient;
import com.prestigeplanner.payment.dto.response.PaymentAuthorizationResponse;
import com.prestigeplanner.payment.entity.PaymentAuthorization;
import com.prestigeplanner.payment.provider.PaymentProvider;
import com.prestigeplanner.payment.provider.PaymentProviderService;
import com.prestigeplanner.payment.provider.PaymentProvider.Snapshot;
import com.prestigeplanner.payment.provider.WebhookVerification;
import com.prestigeplanner.payment.repository.OrganizerFinanceBalanceRepository;
import com.prestigeplanner.payment.repository.PaymentAuthorizationRepository;
import com.prestigeplanner.payment.repository.PaymentOutboxRepository;
import com.prestigeplanner.payment.repository.PaymentSettingsRepository;
import com.prestigeplanner.payment.repository.PaymentTransactionRepository;
import com.prestigeplanner.payment.repository.WithdrawalRepository;
import com.prestigeplanner.payment.service.EscrowService;
import com.prestigeplanner.payment.service.JournalService;
import com.prestigeplanner.payment.service.PaymentFinanceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * What a retry of the same registration must do.
 *
 * <p>The order code PayOS is given is derived from the registration id, so a second {@code create} for the
 * same booking is never a new payment: it is either refused as a duplicate order code — turning a retry into
 * a 500 for an order whose link is still live — or it mints a second link for one booking. Reusing the live
 * link is the only outcome that keeps one order on one payment. A dead link is the exception: it cannot be
 * paid, and PayOS keeps its code, so the retry has to ask for a replacement under a new code.
 */
class PaymentLinkReuseTest {
    private static final UUID USER = UUID.randomUUID();
    private final PaymentAuthorizationRepository authorizations = mock(PaymentAuthorizationRepository.class);
    private final PaymentTransactionRepository transactions = mock(PaymentTransactionRepository.class);
    private final WithdrawalRepository withdrawals = mock(WithdrawalRepository.class);
    private final OrganizerFinanceBalanceRepository balances = mock(OrganizerFinanceBalanceRepository.class);
    private final JournalService journal = mock(JournalService.class);
    private final PaymentSettingsRepository settings = mock(PaymentSettingsRepository.class);
    private final PaymentProviderService providers = mock(PaymentProviderService.class);
    private final PaymentOutboxRepository outbox = mock(PaymentOutboxRepository.class);
    private final UserDirectoryClient users = mock(UserDirectoryClient.class);
    private final EscrowService escrow = mock(EscrowService.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final PaymentFinanceService service = new PaymentFinanceService(
            authorizations, transactions, withdrawals, balances, journal, settings, providers,
            outbox, users, new TransactionTemplate(transactionManager), new ObjectMapper(), escrow);

    @BeforeEach
    void reserveWritesSucceed() {
        when(authorizations.upsert(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"FAILED", "CANCELLED"})
    void bookingRetryReplacesDeadLinkAndPreservesMetadata(String status) {
        UUID registration = UUID.randomUUID(), organizer = UUID.randomUUID(), event = UUID.randomUUID();
        var context = new com.prestigeplanner.payment.provider.PaymentContext(
                "SERVICE_BOOKING", "VENDOR", UUID.randomUUID(), "BKG-2026-001", "SHORTFALL");
        PaymentAuthorization existing = row(registration, status);
        existing.setPurpose(context.purpose());
        existing.setPayeeType(context.payeeType());
        existing.setVendorId(context.vendorId());
        existing.setBookingId(context.bookingId());
        existing.setPaymentKind(context.paymentKind());
        when(authorizations.findByRegistrationIdForUpdate(registration)).thenReturn(Optional.of(existing));
        when(authorizations.findByRegistrationId(registration)).thenReturn(Optional.of(existing));
        PaymentProvider gateway = mock(PaymentProvider.class);
        when(providers.require("PAYOS")).thenReturn(gateway);
        when(gateway.inspect("123456")).thenReturn(Optional.of(new Snapshot(status, null, null)));
        when(gateway.prepareOrderCode(registration, "123456", 0)).thenReturn("999999");
        when(gateway.replace(registration, USER, event, organizer, BigDecimal.TEN, "Booking", "123456", "999999", context))
                .thenReturn(new com.prestigeplanner.payment.provider.PaymentAuthorization(
                        "999999", "PENDING", "https://pay.payos.vn/booking-new", "Checkout"));

        var response = service.authorize(registration, USER, event, organizer, BigDecimal.TEN, "Booking", "PAYOS", context);

        assertThat(response.getPaymentUrl()).isEqualTo("https://pay.payos.vn/booking-new");
        verify(authorizations).updatePaymentContext(registration, context.purpose(), context.payeeType(),
                context.vendorId(), context.bookingId(), context.paymentKind());
        verify(gateway).replace(registration, USER, event, organizer, BigDecimal.TEN, "Booking", "123456", "999999", context);
        verifyNoInteractions(balances);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"DEPOSIT", "SHORTFALL"})
    void bookingRetryReturnsStoredLiveLinkAndInstructionsWithoutCreatingAnother(String kind) {
        UUID registration = UUID.randomUUID(), organizer = UUID.randomUUID(), event = UUID.randomUUID();
        var context = new com.prestigeplanner.payment.provider.PaymentContext(
                "SERVICE_BOOKING", "VENDOR", UUID.randomUUID(), "BKG-2026-001", kind);
        PaymentAuthorization existing = row(registration, "PENDING");
        existing.setPurpose(context.purpose());
        existing.setPayeeType(context.payeeType());
        existing.setVendorId(context.vendorId());
        existing.setBookingId(context.bookingId());
        existing.setPaymentKind(kind);
        existing.setQrCode("stored-qr");
        existing.setAccountNumber("123456");
        existing.setAccountName("ACCOUNT NAME");
        existing.setBankBin("970422");
        existing.setPaymentDescription("Deposit");
        existing.setPaymentExpiresAt(Instant.ofEpochSecond(1800000000L));
        when(authorizations.findByRegistrationIdForUpdate(registration)).thenReturn(Optional.of(existing));
        PaymentProvider gateway = mock(PaymentProvider.class);
        when(providers.require("PAYOS")).thenReturn(gateway);
        when(gateway.inspect("123456")).thenReturn(Optional.of(new Snapshot(Snapshot.PENDING, null, null)));

        for (int attempt = 0; attempt < 2; attempt++) {
            var response = service.authorize(registration, USER, event, organizer, new BigDecimal("5000"),
                    "Booking", "PAYOS", context);
            assertThat(response.getPaymentUrl()).isEqualTo("https://pay.payos.vn/web/link-1");
            assertThat(response.getQrCode()).isEqualTo("stored-qr");
            assertThat(response.getAccountNumber()).isEqualTo("123456");
            assertThat(response.getAccountName()).isEqualTo("ACCOUNT NAME");
            assertThat(response.getBin()).isEqualTo("970422");
            assertThat(response.getDescription()).isEqualTo("Deposit");
            assertThat(response.getOrderCode()).isEqualTo(123456L);
            assertThat(response.getExpiredAt()).isEqualTo(1800000000L);
        }
        verify(gateway, times(2)).inspect("123456");
        verify(gateway, never()).authorize(any(), any(), any(), any(), any(), any(), any(), any());
        verify(gateway, never()).replace(any(), any(), any(), any(), any(), any(), any(), any(), any());
        verify(authorizations, never()).upsert(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void firstBookingIntentStoresMetadataBeforeProviderCall() {
        UUID registration = UUID.randomUUID(), organizer = UUID.randomUUID(), event = UUID.randomUUID();
        var context = new com.prestigeplanner.payment.provider.PaymentContext(
                "SERVICE_BOOKING", "VENDOR", UUID.randomUUID(), "BKG-2026-001", "DEPOSIT");
        PaymentProvider gateway = mock(PaymentProvider.class);
        when(providers.require("PAYOS")).thenReturn(gateway);
        when(gateway.prepareOrderCode(registration, null, 0)).thenReturn("123456");
        when(gateway.authorize(registration, USER, event, organizer, BigDecimal.TEN, "Booking", "123456", context))
                .thenReturn(new com.prestigeplanner.payment.provider.PaymentAuthorization(
                        "123456", "PENDING", "https://pay.payos.vn/booking", "Checkout"));

        var response = service.authorize(registration, USER, event, organizer, BigDecimal.TEN, "Booking", "PAYOS", context);

        assertThat(response.getPaymentUrl()).isEqualTo("https://pay.payos.vn/booking");
        var order = inOrder(authorizations, gateway);
        order.verify(authorizations).updatePaymentContext(registration, context.purpose(), context.payeeType(),
                context.vendorId(), context.bookingId(), context.paymentKind());
        order.verify(gateway).authorize(registration, USER, event, organizer, BigDecimal.TEN, "Booking", "123456", context);
        verifyNoInteractions(balances);
    }

    /**
     * The local identity must exist before the gateway is called. If the URL update fails later, the
     * webhook still has an order code to map back to instead of meeting an empty table.
     */
    @Test
    void reservesTheAuthorizationBeforeCreatingTheGatewayLink() {
        UUID registrationId = UUID.randomUUID();
        BigDecimal amount = new BigDecimal("5000");
        when(authorizations.findByRegistrationIdForUpdate(registrationId)).thenReturn(Optional.empty());
        when(providers.require("PAYOS")).thenReturn(new StubGateway());
        when(providers.authorize(eq("PAYOS"), eq(registrationId), eq(USER), isNull(), isNull(),
                eq(amount), eq("Ticket"), eq("123456")))
                .thenReturn(new com.prestigeplanner.payment.provider.PaymentAuthorization(
                        "123456", "PENDING", "https://pay.payos.vn/web/link-1",
                        "Redirect to the PayOS checkout page"));

        service.authorize(registrationId, USER, null, null, amount, "Ticket", "PAYOS");

        var order = inOrder(authorizations, providers);
        order.verify(authorizations).upsert(any(), eq(registrationId), eq(USER), isNull(), eq(amount),
                eq("PAYOS"), eq("PENDING"), isNull(), eq("Creating payment link"), eq("123456"));
        order.verify(providers).authorize(eq("PAYOS"), eq(registrationId), eq(USER), isNull(), isNull(),
                eq(amount), eq("Ticket"), eq("123456"));
        order.verify(authorizations).upsert(any(), eq(registrationId), eq(USER), isNull(), eq(amount),
                eq("PAYOS"), eq("PENDING"), eq("https://pay.payos.vn/web/link-1"),
                eq("Redirect to the PayOS checkout page"), eq("123456"));
    }

    @Test
    void movesToTheNextOrderCodeWhenTheFirstOneBelongsToAnotherRegistration() {
        UUID registrationId = UUID.randomUUID();
        BigDecimal amount = new BigDecimal("5000");
        PaymentProvider gateway = mock(PaymentProvider.class);
        when(authorizations.findByRegistrationIdForUpdate(registrationId)).thenReturn(Optional.empty());
        when(providers.require("PAYOS")).thenReturn(gateway);
        when(gateway.prepareOrderCode(registrationId, null, 0)).thenReturn("123456");
        when(gateway.prepareOrderCode(registrationId, null, 1)).thenReturn("123457");
        when(authorizations.existsByProviderAndProviderOrderCodeAndRegistrationIdNot(
                "PAYOS", "123456", registrationId)).thenReturn(true);
        when(authorizations.existsByProviderAndProviderOrderCodeAndRegistrationIdNot(
                "PAYOS", "123457", registrationId)).thenReturn(false);
        when(providers.authorize(eq("PAYOS"), eq(registrationId), eq(USER), isNull(), isNull(),
                eq(amount), eq("Ticket"), eq("123457")))
                .thenReturn(new com.prestigeplanner.payment.provider.PaymentAuthorization(
                        "123457", "PENDING", "https://pay.payos.vn/web/link-2",
                        "Redirect to the PayOS checkout page"));

        service.authorize(registrationId, USER, null, null, amount, "Ticket", "PAYOS");

        verify(providers).authorize(eq("PAYOS"), eq(registrationId), eq(USER), isNull(), isNull(),
                eq(amount), eq("Ticket"), eq("123457"));
        verify(authorizations, times(2)).upsert(any(), eq(registrationId), eq(USER), isNull(), eq(amount),
                eq("PAYOS"), eq("PENDING"), any(), anyString(), eq("123457"));
    }

    @Test
    void aRetryOfALiveLinkIsHandedTheLinkThePayerAlreadyHas() {
        UUID registrationId = UUID.randomUUID();
        when(authorizations.findByRegistrationIdForUpdate(registrationId))
                .thenReturn(Optional.of(row(registrationId, "PENDING")));
        when(providers.require("PAYOS")).thenReturn(gateway(new Snapshot(
                Snapshot.PENDING, null, null)));

        PaymentAuthorizationResponse response = service.authorize(registrationId, USER, null, null,
                new BigDecimal("5000"), "Ticket", "PAYOS");

        assertThat(response.getPaymentUrl()).isEqualTo("https://pay.payos.vn/web/link-1");
        assertThat(response.getPaymentId()).isEqualTo("123456");
        // The two things that made the old code wrong: a second link, and a gateway that refused to mint it.
        verify(providers, never()).authorize(anyString(), any(), any(), any(), any(), any(), any());
        verify(authorizations, never()).upsert(any(), any(), any(), any(), any(), anyString(), anyString(),
                anyString(), anyString(), anyString());
    }

    /**
     * A paid link is not a link the payer can use, but it is also not one that may be replaced: the money
     * has already left the payer's bank, and a second link would invite a second payment.
     */
    @Test
    void aPaidLinkIsReportedAsPaidWithoutMintingAnother() {
        UUID registrationId = UUID.randomUUID();
        when(authorizations.findByRegistrationIdForUpdate(registrationId))
                .thenReturn(Optional.of(row(registrationId, "PENDING")));
        when(providers.require("PAYOS")).thenReturn(gateway(new Snapshot(
                Snapshot.PAID, new BigDecimal("5000"), "FT24000000001")));

        PaymentAuthorizationResponse response = service.authorize(registrationId, USER, null, null,
                new BigDecimal("5000"), "Ticket", "PAYOS");

        assertThat(response.getStatus()).isEqualTo("PAID");
        assertThat(response.getPaymentUrl()).isNull();
        verify(providers, never()).authorize(anyString(), any(), any(), any(), any(), any(), any());
        verify(authorizations, never()).upsert(any(), any(), any(), any(), any(), anyString(), anyString(),
                anyString(), anyString(), anyString());
    }

    /** An expired link is not a payment the payer can use, so a retry asks the gateway for a replacement. */
    @Test
    void aLinkTheGatewayNoLongerHonoursIsReplacedUnderANewOrderCode() {
        UUID registrationId = UUID.randomUUID();
        when(authorizations.findByRegistrationIdForUpdate(registrationId))
                .thenReturn(Optional.of(row(registrationId, "PENDING")));
        com.prestigeplanner.payment.provider.PaymentAuthorization replacement =
                new com.prestigeplanner.payment.provider.PaymentAuthorization(
                        "999999", "PENDING", "https://pay.payos.vn/web/link-2",
                        "Redirect to the PayOS checkout page");
        when(providers.require("PAYOS")).thenReturn(gateway(
                new Snapshot(Snapshot.EXPIRED, null, null), replacement));

        PaymentAuthorizationResponse response = service.authorize(registrationId, USER, null, null,
                new BigDecimal("5000"), "Ticket", "PAYOS");

        assertThat(response.getPaymentUrl()).isEqualTo("https://pay.payos.vn/web/link-2");
        assertThat(response.getPaymentId()).isEqualTo("999999");
        // A replacement is a new gateway order, not another create against the dead code.
        verify(providers, never()).authorize(anyString(), any(), any(), any(), any(), any(), any());
        verify(authorizations, times(2)).upsert(any(), eq(registrationId), any(), any(), any(), eq("PAYOS"),
                eq("PENDING"), any(), anyString(), eq("999999"));
    }

    /**
     * A committed intent with no URL is normally a create that is still in flight. After the grace period
     * it is a create that crashed: the old link may exist but its URL was never delivered, so the retry
     * must close it and replace it instead of handing back a link nobody can open.
     */
    @Test
    void aStaleCreatingIntentIsClosedAndReplaced() {
        UUID registrationId = UUID.randomUUID();
        PaymentAuthorization stale = row(registrationId, "PENDING");
        stale.setPaymentUrl(null);
        stale.setUpdatedAt(Instant.now().minus(10, ChronoUnit.MINUTES));
        when(authorizations.findByRegistrationIdForUpdate(registrationId))
                .thenReturn(Optional.of(stale));
        com.prestigeplanner.payment.provider.PaymentAuthorization replacement =
                new com.prestigeplanner.payment.provider.PaymentAuthorization(
                        "999999", "PENDING", "https://pay.payos.vn/web/link-2",
                        "Redirect to the PayOS checkout page");
        when(providers.require("PAYOS")).thenReturn(gateway(
                new Snapshot(Snapshot.EXPIRED, null, null), replacement));

        PaymentAuthorizationResponse response = service.authorize(registrationId, USER, null, null,
                new BigDecimal("5000"), "Ticket", "PAYOS");

        assertThat(response.getPaymentUrl()).isEqualTo("https://pay.payos.vn/web/link-2");
        verify(authorizations).markStatus(registrationId, "FAILED");
        verify(authorizations, times(2)).upsert(any(), eq(registrationId), any(), any(), any(), eq("PAYOS"),
                eq("PENDING"), any(), anyString(), eq("999999"));
    }

    /** A row naming another gateway describes a payment this one did not mint, so its link is not ours. */
    @Test
    void aRowBelongingToAnotherGatewayIsNotReused() {
        UUID registrationId = UUID.randomUUID();
        PaymentAuthorization otherGateway = row(registrationId, "PENDING");
        otherGateway.setProvider("OTHERGW");
        when(authorizations.findByRegistrationIdForUpdate(registrationId))
                .thenReturn(Optional.of(otherGateway));
        when(providers.require("PAYOS")).thenReturn(new StubGateway());
        when(providers.authorize(eq("PAYOS"), eq(registrationId), any(), any(), any(), any(), anyString(),
                eq("123456")))
                .thenReturn(new com.prestigeplanner.payment.provider.PaymentAuthorization(
                        "777777", "PENDING", "https://pay.payos.vn/web/link-3",
                        "Redirect to the PayOS checkout page"));

        PaymentAuthorizationResponse response = service.authorize(registrationId, USER, null, null,
                new BigDecimal("5000"), "Ticket", "PAYOS");

        assertThat(response.getPaymentUrl()).isEqualTo("https://pay.payos.vn/web/link-3");
    }

    /**
     * A local status can lag behind the gateway (a job closed the row a moment before the payer paid). The
     * gateway's answer is the one that matters: hand back the same link and repair the row rather than
     * creating a second one.
     */
    @Test
    void aLocalStatusThatLagsBehindALiveGatewayLinkIsRepaired() {
        UUID registrationId = UUID.randomUUID();
        when(authorizations.findByRegistrationIdForUpdate(registrationId))
                .thenReturn(Optional.of(row(registrationId, "EXPIRED")));
        when(providers.require("PAYOS")).thenReturn(gateway(new Snapshot(
                Snapshot.PENDING, null, null)));

        PaymentAuthorizationResponse response = service.authorize(registrationId, USER, null, null,
                new BigDecimal("5000"), "Ticket", "PAYOS");

        assertThat(response.getPaymentUrl()).isEqualTo("https://pay.payos.vn/web/link-1");
        assertThat(response.getStatus()).isEqualTo("PENDING");
        verify(authorizations).markStatus(registrationId, "PENDING");
    }

    /** A settled row is settled regardless of what the caller is retrying; no second link is minted. */
    @Test
    void aSettledRegistrationIsReportedAsSettledWithoutCallingTheGateway() {
        UUID registrationId = UUID.randomUUID();
        when(authorizations.findByRegistrationIdForUpdate(registrationId))
                .thenReturn(Optional.of(row(registrationId, "SUCCEEDED")));

        PaymentAuthorizationResponse response = service.authorize(registrationId, USER, null, null,
                new BigDecimal("5000"), "Ticket", "PAYOS");

        assertThat(response.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(response.getPaymentUrl()).isNull();
        verifyNoInteractions(providers);
    }

    /** Money arrived, but not the amount this platform asked for: never mint a second link for it. */
    @Test
    void aMismatchedRegistrationIsReportedAsPaidWithoutCallingTheGateway() {
        UUID registrationId = UUID.randomUUID();
        when(authorizations.findByRegistrationIdForUpdate(registrationId))
                .thenReturn(Optional.of(row(registrationId, "AMOUNT_MISMATCH")));

        PaymentAuthorizationResponse response = service.authorize(registrationId, USER, null, null,
                new BigDecimal("5000"), "Ticket", "PAYOS");

        assertThat(response.getStatus()).isEqualTo("PAID");
        assertThat(response.getPaymentUrl()).isNull();
        verifyNoInteractions(providers);
    }

    /**
     * A user-less authorisation can never be settled: transactions.user_id is NOT NULL. Refusing it at the
     * door is what keeps the next row from becoming an orphan, before any gateway or table is touched.
     */
    @Test
    void aRequestWithoutAUserIsRejectedBeforeAnythingIsWritten() {
        UUID registrationId = UUID.randomUUID();

        assertThatThrownBy(() -> service.authorize(registrationId, null, null, null,
                new BigDecimal("5000"), "Ticket", "PAYOS"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        verifyNoInteractions(authorizations, transactions, providers);
    }

    /**
     * A row the webhook already flagged is terminal: the money may have arrived, so a fresh link would be
     * a second payment. The caller gets the review status and no URL; only a person can clear it.
     */
    @Test
    void aRowWaitingForReviewIsNotGivenAnotherLink() {
        UUID registrationId = UUID.randomUUID();
        when(authorizations.findByRegistrationIdForUpdate(registrationId))
                .thenReturn(Optional.of(row(registrationId, "NEEDS_REVIEW")));

        PaymentAuthorizationResponse response = service.authorize(registrationId, USER, null, null,
                new BigDecimal("5000"), "Ticket", "PAYOS");

        assertThat(response.getStatus()).isEqualTo("NEEDS_REVIEW");
        assertThat(response.getPaymentUrl()).isNull();
        verifyNoInteractions(providers);
    }

    private static PaymentAuthorization row(UUID registrationId, String status) {
        return PaymentAuthorization.builder()
                .id(UUID.randomUUID())
                .registrationId(registrationId)
                .userId(USER)
                .amount(new BigDecimal("5000"))
                .provider("PAYOS")
                .status(status)
                .providerOrderCode("123456")
                .paymentUrl("https://pay.payos.vn/web/link-1")
                .message("Redirect to the PayOS checkout page")
                .build();
    }

    private static PaymentProvider gateway(Snapshot snapshot) {
        return gateway(snapshot, null);
    }

    private static PaymentProvider gateway(Snapshot snapshot,
                                           com.prestigeplanner.payment.provider.PaymentAuthorization replacement) {
        return new StubGateway() {
            @Override
            public Optional<Snapshot> inspect(String providerOrderCode) {
                return Optional.of(snapshot);
            }

            @Override
            public com.prestigeplanner.payment.provider.PaymentAuthorization replace(
                    UUID registrationId, UUID userId, UUID eventId, UUID organizerId, BigDecimal amount,
                    String description, String abandonedOrderCode) {
                if (replacement == null)
                    throw new UnsupportedOperationException("this test did not ask for a replacement");
                return replacement;
            }
        };
    }

    private static class StubGateway implements PaymentProvider {
        @Override
        public com.prestigeplanner.payment.provider.PaymentAuthorization authorize(UUID registrationId, UUID userId,
                                                                                   UUID eventId, UUID organizerId,
                                                                                   BigDecimal amount, String description) {
            throw new UnsupportedOperationException("the port itself is mocked in this test");
        }

        @Override
        public String prepareOrderCode(UUID registrationId, String abandonedOrderCode) {
            return abandonedOrderCode == null || abandonedOrderCode.isBlank() ? "123456" : "999999";
        }

        @Override
        public WebhookVerification verifyWebhook(String rawBody, Map<String, String> headers) {
            throw new UnsupportedOperationException("not used when authorising");
        }

        @Override
        public Optional<Snapshot> inspect(String providerOrderCode) {
            return Optional.empty();
        }

        @Override
        public String providerName() {
            return "PAYOS";
        }
    }
}
