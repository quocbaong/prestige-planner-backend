package com.prestigeplanner.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "organizer_profiles")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrganizerProfile {
    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "user_id")
    private UUID userId;

    @Column(name = "company_name")
    private String companyName;

    @Column(name = "phone")
    private String phone;

    @Column(name = "address")
    private String address;

    @Column(name = "bio")
    private String bio;

    @Column(name = "website")
    private String website;

    @Column(name = "logo_url")
    private String logoUrl;

    @Column(name = "tax_code")
    private String taxCode;

    @Column(name = "representative")
    private String representative;

    @Column(name = "category")
    private String category;

    @Column(name = "bank_account")
    private String bankAccount;

    @Column(name = "bank_name")
    private String bankName;

    @Column(name = "bank_owner")
    private String bankOwner;

    @Column(name = "is_verified")
    private boolean verified;

    @Column(name = "total_revenue")
    private BigDecimal totalRevenue;

    @Column(name = "available_balance")
    private BigDecimal availableBalance;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @jakarta.persistence.PrePersist
    void applyInsertDefaults() {
        Instant now = Instant.now();
        if (createdAt == null) createdAt = now;
        if (updatedAt == null) updatedAt = now;
        if (totalRevenue == null) totalRevenue = BigDecimal.ZERO;
        if (availableBalance == null) availableBalance = BigDecimal.ZERO;
    }

    @jakarta.persistence.PreUpdate
    void touchUpdateTimestamp() {
        if (createdAt == null) createdAt = Instant.now();
        updatedAt = Instant.now();
        if (totalRevenue == null) totalRevenue = BigDecimal.ZERO;
        if (availableBalance == null) availableBalance = BigDecimal.ZERO;
    }
}
