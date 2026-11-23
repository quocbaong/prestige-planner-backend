package com.prestigeplanner.payment.service;

import com.prestigeplanner.payment.dto.request.CreateWithdrawalRequest;
import com.prestigeplanner.payment.dto.response.*;
import com.prestigeplanner.payment.entity.LedgerAccount;
import com.prestigeplanner.payment.entity.VendorFinanceBalance;
import com.prestigeplanner.payment.entity.Withdrawal;
import com.prestigeplanner.payment.repository.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class VendorFinanceService {
    private final VendorFinanceBalanceRepository balances;
    private final WithdrawalRepository withdrawals;
    private final VendorFinanceRepository finance;
    private final JournalService journal;

    public VendorFinanceService(VendorFinanceBalanceRepository balances, WithdrawalRepository withdrawals,
                                VendorFinanceRepository finance, JournalService journal) {
        this.balances = balances;
        this.withdrawals = withdrawals;
        this.finance = finance;
        this.journal = journal;
    }

    @Transactional(readOnly = true)
    public FinanceOverviewResponse overview(UUID vendorId) {
        BigDecimal total = balances.findById(vendorId).map(VendorFinanceBalance::getTotalRevenue)
                .orElse(BigDecimal.ZERO);
        BigDecimal refund = finance.refunds(vendorId);
        BigDecimal net = finance.earnedNet(vendorId);
        // Refunded deposits never entered vendor payable; withdrawals are not lost revenue.
        return new FinanceOverviewResponse(total, total.subtract(net), refund, net,
                journal.vendorPayable(vendorId), withdrawals.vendorPendingAmount(vendorId));
    }

    @Transactional(readOnly = true)
    public List<TransactionResponse> transactions(UUID vendorId) { return finance.transactions(vendorId); }

    @Transactional(readOnly = true)
    public List<WithdrawalResponse> withdrawals(UUID vendorId) { return withdrawals.findByVendor(vendorId); }

    @Transactional
    public WithdrawalResponse createWithdrawal(UUID vendorId, CreateWithdrawalRequest request) {
        BigDecimal amount = request.getAmount();
        if (amount == null || amount.signum() <= 0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "S\u1ed1 ti\u1ec1n r\u00fat ph\u1ea3i l\u1edbn h\u01a1n 0");
        // This conditional update locks the projection until both the journal and request commit.
        if (balances.decrementIfSufficient(vendorId, amount) != 1
                || journal.vendorPayable(vendorId).compareTo(amount) < 0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "S\u1ed1 d\u01b0 kh\u1ea3 d\u1ee5ng kh\u00f4ng \u0111\u1ee7 \u0111\u1ec3 r\u00fat ti\u1ec1n");
        UUID id = UUID.randomUUID();
        if (!journal.post("WITHDRAWAL_REQUESTED", "WITHDRAWAL", id, "withdrawal:" + id,
                "Nh\u00e0 cung c\u1ea5p y\u00eau c\u1ea7u r\u00fat ti\u1ec1n", List.of(
                JournalService.Posting.debit(LedgerAccount.VENDOR_PAYABLE, vendorId, amount),
                JournalService.Posting.credit(LedgerAccount.PAYOUT_CLEARING, vendorId, amount))))
            throw new IllegalStateException("Y\u00eau c\u1ea7u r\u00fat ti\u1ec1n \u0111\u00e3 \u0111\u01b0\u1ee3c ghi s\u1ed5");
        withdrawals.saveAndFlush(Withdrawal.builder().id(id).organizerId(vendorId).payeeType("VENDOR")
                .amount(amount).bankName(request.getBankName()).bankAccount(request.getBankAccount())
                .accountOwner(request.getAccountOwner()).build());
        return withdrawals.findResponseById(id).orElseThrow();
    }
}
