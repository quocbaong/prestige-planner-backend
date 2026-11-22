package com.prestigeplanner.user.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "upgrade_requests")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UpgradeRequest {
    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "target_role", nullable = false, length = 20)
    private String targetRole;

    @Column(name = "entity_type", nullable = false, length = 20)
    private String entityType;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Column(name = "legal_name", nullable = false, length = 200)
    private String legalName;

    @Column(name = "tax_code", length = 20)
    private String taxCode;

    @Column(name = "representative_name", length = 200)
    private String representativeName;

    @Column(name = "phone", nullable = false, length = 20)
    private String phone;

    @Column(name = "address", nullable = false, columnDefinition = "text")
    private String address;

    @Column(name = "portfolio_url", length = 500)
    private String portfolioUrl;

    @Column(name = "capability", columnDefinition = "text")
    private String capability;

    @Column(name = "bank_name", nullable = false, length = 100)
    private String bankName;

    @Column(name = "bank_account_number", nullable = false, length = 30)
    private String bankAccountNumber;

    @Column(name = "bank_account_name", nullable = false, length = 200)
    private String bankAccountName;

    @Column(name = "document_key", nullable = false, length = 300)
    private String documentKey;

    @Column(name = "document_name", nullable = false, length = 255)
    private String documentName;

    @Column(name = "document_content_type", nullable = false, length = 100)
    private String documentContentType;

    @Column(name = "document_size", nullable = false)
    private long documentSize;

    @Column(name = "admin_note", columnDefinition = "text")
    private String adminNote;

    @Column(name = "reviewed_by")
    private UUID reviewedBy;

    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    @Column(name = "withdrawn_at")
    private Instant withdrawnAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void applyInsertDefaults() {
        Instant now = Instant.now();
        if (createdAt == null) createdAt = now;
        if (updatedAt == null) updatedAt = now;
        if (status == null) status = "PENDING";
    }

    @PreUpdate
    void touchUpdateTimestamp() {
        updatedAt = Instant.now();
    }
}
