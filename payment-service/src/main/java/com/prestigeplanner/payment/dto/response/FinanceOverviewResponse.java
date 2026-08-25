package com.prestigeplanner.payment.dto.response;

import java.math.BigDecimal;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FinanceOverviewResponse {
    private BigDecimal totalRevenue;
    private BigDecimal platformFee;
    private BigDecimal refund;
    private BigDecimal netRevenue;
    private BigDecimal availableBalance;
    private BigDecimal pendingWithdrawals;
}
