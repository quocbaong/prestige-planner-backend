package com.prestigeplanner.payment.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * One balanced movement in the ledger. The header carries why the entry exists ({@code entryType},
 * {@code referenceType} plus {@code referenceId}) and {@code idempotencyKey}, which is the unique key
 * that turns a replay into a no-op instead of a double posting.
 */
@Entity
@Table(name = "journal_entries")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class JournalEntry {
    @Id
    private UUID id;

    @Column(name = "entry_type", nullable = false)
    private String entryType;

    @Column(name = "reference_type", nullable = false)
    private String referenceType;

    @Column(name = "reference_id", nullable = false)
    private UUID referenceId;

    @Column(name = "idempotency_key", nullable = false)
    private String idempotencyKey;

    private String memo;

    @Column(name = "occurred_at")
    private Instant occurredAt;

    @PrePersist
    void onCreate() {
        if (occurredAt == null) occurredAt = Instant.now();
    }
}
