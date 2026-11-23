package com.prestigeplanner.payment.entity;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "vendor_finance_balances")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class VendorFinanceBalance {
    @Id @Column(name = "vendor_id") private UUID vendorId;
    @Builder.Default
    @Column(name = "total_revenue") private BigDecimal totalRevenue = BigDecimal.ZERO;
    @Builder.Default
    @Column(name = "available_balance") private BigDecimal availableBalance = BigDecimal.ZERO;
    @Builder.Default
    @Column(name = "calculated_at") private Instant calculatedAt = Instant.now();
}
