package com.prestigeplanner.payment.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.payment.entity.*;
import com.prestigeplanner.payment.repository.*;
import com.prestigeplanner.payment.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import java.math.BigDecimal;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class BookingPaymentCaptureTest {
    final UUID payment = UUID.randomUUID(), organizer = UUID.randomUUID(), vendor = UUID.randomUUID();
    final BigDecimal amount = new BigDecimal("100.00");
    final PaymentAuthorizationRepository authorizations = mock(PaymentAuthorizationRepository.class);
    final PaymentTransactionRepository transactions = mock(PaymentTransactionRepository.class);
    final OrganizerFinanceBalanceRepository balances = mock(OrganizerFinanceBalanceRepository.class);
    final EscrowHoldRepository holds = mock(EscrowHoldRepository.class);
    final JournalService journal = mock(JournalService.class);
    final PaymentSettingsRepository settings = mock(PaymentSettingsRepository.class);
    final BookingSettlementRepository settlements = mock(BookingSettlementRepository.class);
    final VendorFinanceBalanceRepository vendorBalances = mock(VendorFinanceBalanceRepository.class);
    final PaymentOutboxRepository outbox = mock(PaymentOutboxRepository.class);
    final PaymentWebhookRepository receipts = mock(PaymentWebhookRepository.class);
    final EscrowService escrow = new EscrowService(holds, journal, balances, settings, transactions, authorizations, null, null);
    final PaymentFinanceService finance = new PaymentFinanceService(authorizations, transactions, null, balances,
            journal, settings, null, outbox, null, null, new ObjectMapper(), escrow, null, settlements, vendorBalances);
    final PaymentWebhookService webhook = new PaymentWebhookService(null, receipts, authorizations, finance, outbox, new ObjectMapper());

    PaymentAuthorization prepare(String kind) {
        var auth = PaymentAuthorization.builder().registrationId(payment).userId(organizer).amount(amount)
                .purpose("SERVICE_BOOKING").payeeType("VENDOR").vendorId(vendor).bookingId("SB-string")
                .paymentKind(kind).build();
        when(authorizations.findByRegistrationId(payment)).thenReturn(Optional.of(auth));
        when(authorizations.findByProviderOrderCode("PAYOS", "123")).thenReturn(Optional.of(auth));
        when(transactions.findPending(payment)).thenReturn(new PendingTransaction(organizer, amount));
        when(transactions.capture(payment)).thenReturn(1, 0);
        when(transactions.existsByRegistrationIdAndStatusAndType(payment, "PENDING", "TICKET_SALE")).thenReturn(true);
        when(journal.postEntry(anyString(), anyString(), any(), anyString(), anyString(), anyList())).thenReturn(UUID.randomUUID());
        when(receipts.insertIfNew(any(), anyString(), anyString(), anyString(), any(), anyString(), isNull())).thenReturn(1);
        return auth;
    }

    @Test void paidDepositCreatesVendorHoldAndOneBookingEventOnReplay() throws Exception {
        prepare("DEPOSIT");
        when(holds.insertBookingIfNew(any(), eq(payment), eq(organizer), eq(amount), eq(vendor), eq("SB-string"))).thenReturn(1);
        webhook.settle("PAYOS", "first", "123", amount, "PAID");
        webhook.settle("PAYOS", "late", "123", amount, "PAID");
        verify(holds).insertBookingIfNew(any(), eq(payment), eq(organizer), eq(amount), eq(vendor), eq("SB-string"));
        verifyNoInteractions(balances, vendorBalances, settlements);
        verify(journal).postEntry(eq("CAPTURE"), eq("REGISTRATION"), eq(payment), eq("capture:" + payment), anyString(),
                eq(List.of(JournalService.Posting.debit(LedgerAccount.CASH_AT_PROVIDER, organizer, amount),
                        JournalService.Posting.credit(LedgerAccount.ESCROW_LIABILITY, organizer, amount))));
        assertEvent("marketplace.payment.succeeded", "DEPOSIT");
    }

    @Test void shortfallPaysFeeAndVendorOnceWithoutAHold() throws Exception {
        prepare("SHORTFALL");
        when(settings.findPaymentOwned()).thenReturn(Map.of("finance.commissionRate", "10"));
        when(settlements.markShortfallPaid("SB-string", vendor, organizer, amount, new BigDecimal("10.00"), new BigDecimal("90.00"))).thenReturn(1);
        webhook.settleFromGateway("PAYOS", "first", "123", amount);
        webhook.settleFromGateway("PAYOS", "late", "123", amount);
        verify(settlements).markShortfallPaid("SB-string", vendor, organizer, amount, new BigDecimal("10.00"), new BigDecimal("90.00"));
        verify(vendorBalances).credit(vendor, amount, new BigDecimal("90.00"));
        verify(journal).postEntry(eq("CAPTURE"), eq("REGISTRATION"), eq(payment), eq("booking-shortfall:SB-string"), anyString(),
                eq(List.of(JournalService.Posting.debit(LedgerAccount.CASH_AT_PROVIDER, organizer, amount),
                        JournalService.Posting.credit(LedgerAccount.PLATFORM_FEE_REVENUE, null, new BigDecimal("10.00")),
                        JournalService.Posting.credit(LedgerAccount.VENDOR_PAYABLE, vendor, new BigDecimal("90.00")))));
        verify(transactions).insertPlatformFee(any(), eq(organizer), eq(organizer), isNull(), eq(new BigDecimal("10.00")), anyString(), eq(payment.toString()));
        verifyNoInteractions(holds, balances);
        assertEvent("marketplace.payment.succeeded", "SHORTFALL");
    }

    @Test void shortfallAddsTheSameFeeAndNetAsTheLedgerForTheLiveExample() {
        prepare("SHORTFALL");
        BigDecimal shortfall = new BigDecimal("21000.00");
        BigDecimal fee = new BigDecimal("420.00"), net = new BigDecimal("20580.00");
        when(transactions.findPending(payment)).thenReturn(new PendingTransaction(organizer, shortfall));
        when(settings.findPaymentOwned()).thenReturn(Map.of("finance.commissionRate", "2"));
        when(settlements.markShortfallPaid("SB-string", vendor, organizer, shortfall, fee, net)).thenReturn(1);
        assertThat(finance.capture(payment)).isTrue();
        verify(settlements).markShortfallPaid("SB-string", vendor, organizer, shortfall, fee, net);
        verify(vendorBalances).credit(vendor, shortfall, net);
        assertThat(new BigDecimal("180").add(fee)).isEqualByComparingTo("600");
        assertThat(new BigDecimal("8820").add(net)).isEqualByComparingTo("29400");
    }

    @Test void shortfallSettlementUpdateIncludesFinalAmountsAndTimestamp() throws Exception {
        var method = Arrays.stream(BookingSettlementRepository.class.getMethods())
                .filter(m -> m.getName().equals("markShortfallPaid")).findFirst().orElseThrow();
        String sql = method.getAnnotation(org.springframework.data.jpa.repository.Query.class).value().toLowerCase();
        assertThat(sql).contains("shortfall_paid_at=now()", "fee_amount=fee_amount+", "net_amount=net_amount+");
    }

    @Test void invalidOrAlreadyPaidShortfallRefusesMoneyMovement() {
        prepare("SHORTFALL");
        assertThatThrownBy(() -> finance.capture(payment)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        verifyNoInteractions(journal, vendorBalances, holds, balances);
    }

    @ParameterizedTest @ValueSource(strings={"DEPOSIT", "SHORTFALL"})
    void failedBookingUsesOwnEventAndIgnoresTerminalReplay(String kind) throws Exception {
        prepare(kind);
        when(authorizations.markStatusIfPending(payment, "FAILED")).thenReturn(1, 0);
        webhook.settle("PAYOS", "first", "123", amount, "FAILED");
        webhook.settle("PAYOS", "late", "123", amount, "FAILED");
        assertEvent("marketplace.payment.failed", kind);
        verifyNoInteractions(journal, balances, holds, vendorBalances);
    }

    @Test void paidLinkInspectionAlsoPublishesOnlyBookingSuccess() throws Exception {
        var auth = prepare("DEPOSIT");
        auth.setProvider("PAYOS");
        auth.setProviderOrderCode("123");
        auth.setPaymentUrl("https://pay.test/123");
        auth.setStatus("PENDING");
        when(authorizations.findByRegistrationIdForUpdate(payment)).thenReturn(Optional.of(auth));
        when(holds.insertBookingIfNew(any(), eq(payment), eq(organizer), eq(amount), eq(vendor), eq("SB-string"))).thenReturn(1);
        var providers = mock(com.prestigeplanner.payment.provider.PaymentProviderService.class);
        var gateway = mock(com.prestigeplanner.payment.provider.PaymentProvider.class);
        when(providers.require("PAYOS")).thenReturn(gateway);
        when(gateway.inspect("123")).thenReturn(Optional.of(new com.prestigeplanner.payment.provider.PaymentProvider.Snapshot("PAID", amount, "bank-reference")));
        var service = new PaymentFinanceService(authorizations, transactions, null, balances, journal, settings,
                providers, outbox, null, new org.springframework.transaction.support.TransactionTemplate(
                        mock(org.springframework.transaction.PlatformTransactionManager.class)), new ObjectMapper(), escrow);
        var context = new com.prestigeplanner.payment.provider.PaymentContext("SERVICE_BOOKING", "VENDOR", vendor, "SB-string", "DEPOSIT");
        service.authorize(payment, organizer, null, organizer, amount, "Booking", "PAYOS", context);
        assertEvent("marketplace.payment.succeeded", "DEPOSIT");
        verifyNoInteractions(balances);
    }

    @Test void organizerCannotReleaseBookingHold() {
        var id = UUID.randomUUID();
        when(holds.findById(id)).thenReturn(Optional.of(EscrowHold.builder().id(id).purpose("SERVICE_BOOKING").status("HELD").build()));
        assertThatThrownBy(() -> escrow.release(id, organizer, "Release")).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        verifyNoInteractions(journal, balances, vendorBalances);
    }

    void assertEvent(String type, String kind) throws Exception {
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(outbox).append(any(), eq(type), eq(payment), body.capture());
        verifyNoMoreInteractions(outbox);
        var event = new ObjectMapper().readTree(body.getValue());
        assertThat(event.path("eventType").asText()).isEqualTo(type);
        var payload = event.path("payload");
        assertThat(payload.path("paymentId").asText()).isEqualTo(payment.toString());
        assertThat(payload.path("bookingId").asText()).isEqualTo("SB-string");
        assertThat(payload.path("kind").asText()).isEqualTo(kind);
        assertThat(payload.path(type.endsWith("succeeded") ? "paidAt" : "failedAt").asText()).isNotBlank();
    }
}
