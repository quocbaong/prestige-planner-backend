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
@Table(name = "payment_authorizations")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentAuthorization {
    @Id private UUID id;
    @Column(name = "registration_id", nullable = false, unique = true) private UUID registrationId;
    @Column(name = "user_id") private UUID userId;
    @Column(name = "event_id") private UUID eventId;
    private BigDecimal amount;
    private String currency;
    private String provider;
    private String status;
    @Column(name = "payment_url") private String paymentUrl;
    private String message;
    @Column(name = "created_at") private Instant createdAt;
    @Column(name = "updated_at") private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (currency == null) currency = "VND";
        if (provider == null) provider = "MOCK";
        if (status == null) status = "PENDING";
        if (createdAt == null) createdAt = now;
        if (updatedAt == null) updatedAt = now;
    }

    @PreUpdate
    void onUpdate() { updatedAt = Instant.now(); }
}
