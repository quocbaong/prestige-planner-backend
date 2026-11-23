package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.dto.request.CreateWithdrawalRequest;
import com.prestigeplanner.payment.dto.response.WithdrawalResponse;
import com.prestigeplanner.payment.entity.*;
import com.prestigeplanner.payment.repository.*;
import com.prestigeplanner.payment.service.*;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class VendorFinanceServiceTest {
    final UUID vendor = UUID.randomUUID();
    final VendorFinanceBalanceRepository balances = mock(VendorFinanceBalanceRepository.class);
    final WithdrawalRepository withdrawals = mock(WithdrawalRepository.class);
    final VendorFinanceRepository finance = mock(VendorFinanceRepository.class);
    final JournalService journal = mock(JournalService.class);
    final VendorFinanceService service = new VendorFinanceService(balances, withdrawals, finance, journal);
    final CreateWithdrawalRequest request = new CreateWithdrawalRequest(new BigDecimal("1000"), "Bank", "123", "Owner");

    @Test void overviewUsesJournalRatherThanProjectionForAvailability() {
        when(balances.findById(vendor)).thenReturn(Optional.of(VendorFinanceBalance.builder()
                .totalRevenue(new BigDecimal("10000")).availableBalance(BigDecimal.ZERO).build()));
        when(finance.earnedNet(vendor)).thenReturn(new BigDecimal("9000"));
        when(finance.refunds(vendor)).thenReturn(BigDecimal.ZERO);
        when(journal.vendorPayable(vendor)).thenReturn(new BigDecimal("7000"));
        when(withdrawals.vendorPendingAmount(vendor)).thenReturn(new BigDecimal("2000"));
        var result = service.overview(vendor);
        assertThat(result.getAvailableBalance()).isEqualByComparingTo("7000");
        assertThat(result.getPlatformFee()).isEqualByComparingTo("1000");
        assertThat(result.getNetRevenue()).isEqualByComparingTo("9000");
        assertThat(result.getPendingWithdrawals()).isEqualByComparingTo("2000");
    }
    @Test void refundedDepositsDoNotReduceEarnedVendorRevenue() {
        when(balances.findById(vendor)).thenReturn(Optional.of(VendorFinanceBalance.builder()
                .totalRevenue(new BigDecimal("120000")).build()));
        when(finance.earnedNet(vendor)).thenReturn(new BigDecimal("117600"));
        when(finance.refunds(vendor)).thenReturn(new BigDecimal("18000"));
        when(journal.vendorPayable(vendor)).thenReturn(new BigDecimal("117600"));
        when(withdrawals.vendorPendingAmount(vendor)).thenReturn(BigDecimal.ZERO);
        var result = service.overview(vendor);
        assertThat(result.getRefund()).isEqualByComparingTo("18000");
        assertThat(result.getNetRevenue()).isEqualByComparingTo("117600");
    }
    @Test void insufficientProjectionDoesNotPostMoney() {
        assertThatThrownBy(() -> service.createWithdrawal(vendor, request))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        verifyNoInteractions(journal, withdrawals);
    }
    @Test void insufficientJournalDoesNotPostMoney() {
        when(balances.decrementIfSufficient(vendor, request.getAmount())).thenReturn(1);
        when(journal.vendorPayable(vendor)).thenReturn(new BigDecimal("999"));
        assertThatThrownBy(() -> service.createWithdrawal(vendor, request)).isInstanceOf(ResponseStatusException.class);
        verify(journal, never()).post(any(), any(), any(), any(), any(), any());
        verifyNoInteractions(withdrawals);
    }
    @Test void validWithdrawalReservesVendorPayableAndPersistsPayeeType() {
        when(balances.decrementIfSufficient(vendor, request.getAmount())).thenReturn(1);
        when(journal.vendorPayable(vendor)).thenReturn(new BigDecimal("1000"));
        when(journal.post(any(), any(), any(), any(), any(), any())).thenReturn(true);
        when(withdrawals.findResponseById(any())).thenReturn(Optional.of(WithdrawalResponse.builder().payeeType("VENDOR").payeeId(vendor).build()));
        assertThat(service.createWithdrawal(vendor, request).getPayeeType()).isEqualTo("VENDOR");
        var saved = ArgumentCaptor.forClass(Withdrawal.class);
        verify(withdrawals).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getOrganizerId()).isEqualTo(vendor);
        assertThat(saved.getValue().getPayeeType()).isEqualTo("VENDOR");
        verify(journal).post(eq("WITHDRAWAL_REQUESTED"), eq("WITHDRAWAL"), any(), any(), any(),
                argThat(p -> p.get(0).account() == LedgerAccount.VENDOR_PAYABLE && p.get(0).organizerId().equals(vendor)
                        && p.get(0).debit().compareTo(request.getAmount()) == 0
                        && p.get(1).account() == LedgerAccount.PAYOUT_CLEARING));
    }
    @Test void listsAreScopedToVendor() {
        service.transactions(vendor);
        service.withdrawals(vendor);
        verify(finance).transactions(vendor);
        verify(withdrawals).findByVendor(vendor);
    }
    @Test void vendorObligationsUseJournalWithdrawalsAndBookingHolds() {
        var organizerBalances = mock(OrganizerFinanceBalanceRepository.class);
        var holds = mock(EscrowHoldRepository.class);
        when(journal.vendorPayable(vendor)).thenReturn(BigDecimal.ONE);
        when(withdrawals.countVendorOpenObligations(vendor)).thenReturn(2L);
        when(holds.countVendorOpenObligations(vendor)).thenReturn(3L);
        var obligations = new PaymentObligationsService(organizerBalances, withdrawals, holds, journal);
        var result = obligations.obligations(vendor, "VENDOR");
        assertThat(result.clear()).isFalse();
        assertThat(result.blockers()).extracting(b -> b.code()).containsExactly("POSITIVE_BALANCE", "PENDING_WITHDRAWAL", "ESCROW_HELD");
        verifyNoInteractions(organizerBalances);
        when(journal.vendorPayable(vendor)).thenReturn(BigDecimal.ZERO);
        when(withdrawals.countVendorOpenObligations(vendor)).thenReturn(0L);
        when(holds.countVendorOpenObligations(vendor)).thenReturn(0L);
        assertThat(obligations.obligations(vendor, "VENDOR").clear()).isTrue();
    }

    @Test void adminListsIncludeBothPayeeTypesAndIds() {
        var repository = mock(WithdrawalRepository.class, CALLS_REAL_METHODS);
        UUID organizer = UUID.randomUUID();
        when(repository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(
                Withdrawal.builder().id(UUID.randomUUID()).organizerId(vendor).payeeType("VENDOR").build(),
                Withdrawal.builder().id(UUID.randomUUID()).organizerId(organizer).payeeType("ORGANIZER").build()));
        var result = repository.findAllResponses();
        assertThat(result).extracting(WithdrawalResponse::getPayeeType).containsExactly("VENDOR", "ORGANIZER");
        assertThat(result).extracting(WithdrawalResponse::getPayeeId).containsExactly(vendor, organizer);
    }
}
