package com.prestigeplanner.payment.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Payment-owned projection; this is not a ledger. */
@Entity
@Table(name = "organizer_finance_balances")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrganizerFinanceBalance {
    @Id
    @Column(name = "organizer_id")
    private UUID organizerId;

    @Column(name = "total_revenue", nullable = false)
    private BigDecimal totalRevenue;

    @Column(name = "available_balance", nullable = false)
    private BigDecimal availableBalance;

    @Column(name = "source_total_revenue")
    private BigDecimal sourceTotalRevenue;

    @Column(name = "source_available_balance")
    private BigDecimal sourceAvailableBalance;

    @Column(name = "calculated_at")
    private Instant calculatedAt;

    @Column(name = "backfilled_at")
    private Instant backfilledAt;

    @PrePersist
    @PreUpdate
    void applyDefaults() {
        if (totalRevenue == null) totalRevenue = BigDecimal.ZERO;
        if (availableBalance == null) availableBalance = BigDecimal.ZERO;
        if (calculatedAt == null) calculatedAt = Instant.now();
    }
}
