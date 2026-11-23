package com.prestigeplanner.payment.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "withdrawal_requests")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Withdrawal {
    @Id private UUID id;
    @Column(name = "organizer_id", nullable = false) private UUID organizerId;
    @Builder.Default
    @Column(name = "payee_type", nullable = false, length = 20) private String payeeType = "ORGANIZER";
    private BigDecimal amount;
    @Column(name = "bank_account") private String bankAccount;
    @Column(name = "bank_name") private String bankName;
    @Column(name = "account_owner") private String accountOwner;
    private String status;
    private String note;
    @Column(name = "admin_note") private String adminNote;
    @Column(name = "processed_by") private UUID processedBy;
    @Column(name = "processing_by") private UUID processingBy;
    @Column(name = "requested_at") private Instant requestedAt;
    @Column(name = "processing_started_at") private Instant processingStartedAt;
    @Column(name = "processed_at") private Instant processedAt;
    @Column(name = "transfer_reference") private String transferReference;
    @Column(name = "paid_at") private Instant paidAt;
    @org.hibernate.annotations.Formula("exists (select 1 from withdrawal_proofs p where p.withdrawal_id = id)")
    private boolean hasProof;
    @Column(name = "created_at") private Instant createdAt;
    @Column(name = "updated_at") private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (status == null) status = "PENDING";
        if (requestedAt == null) requestedAt = now;
        if (createdAt == null) createdAt = now;
        if (updatedAt == null) updatedAt = now;
    }

    @PreUpdate
    void onUpdate() { updatedAt = Instant.now(); }
}
