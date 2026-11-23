package com.prestigeplanner.payment.service;

import com.prestigeplanner.payment.dto.response.ObligationsResponse;
import com.prestigeplanner.payment.entity.OrganizerFinanceBalance;
import com.prestigeplanner.payment.repository.EscrowHoldRepository;
import com.prestigeplanner.payment.repository.OrganizerFinanceBalanceRepository;
import com.prestigeplanner.payment.repository.WithdrawalRepository;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class PaymentObligationsService {
    private final OrganizerFinanceBalanceRepository balances;
    private final WithdrawalRepository withdrawals;
    private final EscrowHoldRepository holds;
    private final JournalService journal;

    public PaymentObligationsService(OrganizerFinanceBalanceRepository balances, WithdrawalRepository withdrawals,
                                     EscrowHoldRepository holds, JournalService journal) {
        this.journal = journal;
        this.balances = balances;
        this.withdrawals = withdrawals;
        this.holds = holds;
    }

    @Transactional(readOnly = true)
    public ObligationsResponse obligations(UUID organizerId) {
        return obligations(organizerId, "ORGANIZER");
    }

    @Transactional(readOnly = true)
    public ObligationsResponse obligations(UUID userId, String role) {
        boolean vendor = "VENDOR".equals(role);
        if (!vendor && !"ORGANIZER".equals(role))
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "Vai tr\u00f2 kh\u00f4ng h\u1ee3p l\u1ec7");
        UUID organizerId = userId;
        List<ObligationsResponse.Blocker> blockers = new ArrayList<>();
        if (vendor ? journal.vendorPayable(userId).signum() > 0
                : balances.findByOrganizer(organizerId).map(OrganizerFinanceBalance::getAvailableBalance)
                .filter(balance -> balance.compareTo(BigDecimal.ZERO) > 0).isPresent()) {
            blockers.add(new ObligationsResponse.Blocker("payment-service", "POSITIVE_BALANCE",
                    "S\u1ed1 d\u01b0 kh\u1ea3 d\u1ee5ng c\u00f2n l\u1edbn h\u01a1n 0", 1));
        }
        long withdrawalCount = vendor ? withdrawals.countVendorOpenObligations(userId)
                : withdrawals.countOpenObligations(organizerId);
        if (withdrawalCount > 0) {
            blockers.add(new ObligationsResponse.Blocker("payment-service", "PENDING_WITHDRAWAL",
                    "C\u00f2n y\u00eau c\u1ea7u r\u00fat ti\u1ec1n ch\u01b0a \u0111\u01b0\u1ee3c x\u1eed l\u00fd", withdrawalCount));
        }
        long holdCount = vendor ? holds.countVendorOpenObligations(userId) : holds.countOpenObligations(organizerId);
        if (holdCount > 0) {
            blockers.add(new ObligationsResponse.Blocker("payment-service", "ESCROW_HELD",
                    "C\u00f2n ti\u1ec1n \u0111ang \u0111\u01b0\u1ee3c gi\u1eef k\u00fd qu\u1ef9", holdCount));
        }
        return new ObligationsResponse(blockers.isEmpty(), blockers);
    }
}
