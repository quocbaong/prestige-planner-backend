package com.prestigeplanner.payment.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * One leg of a {@link JournalEntry}. Nothing reads lines yet, but the mapping is here so that
 * {@code ddl-auto=validate} checks this table against the migration at boot: a column renamed in a
 * later migration then fails startup instead of failing while money is moving.
 *
 * <p>{@code organizerId} is null for platform-level legs such as the commission revenue account.
 */
@Entity
@Table(name = "journal_lines")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class JournalLine {
    @Id
    private UUID id;

    @Column(name = "entry_id", nullable = false)
    private UUID entryId;

    @Column(name = "account_code", nullable = false)
    private String accountCode;

    @Column(name = "organizer_id")
    private UUID organizerId;

    @Column(nullable = false)
    private BigDecimal debit;

    @Column(nullable = false)
    private BigDecimal credit;

    @Column(name = "created_at")
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        if (credit == null) credit = BigDecimal.ZERO;
        if (debit == null) debit = BigDecimal.ZERO;
        if (createdAt == null) createdAt = Instant.now();
    }
}
