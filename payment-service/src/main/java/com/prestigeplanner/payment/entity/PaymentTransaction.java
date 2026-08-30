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
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import com.fasterxml.jackson.databind.JsonNode;

@Entity
@Table(name = "transactions")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentTransaction {
    @Id private UUID id;
    @Column(name = "user_id", nullable = false) private UUID userId;
    @Column(name = "organizer_id") private UUID organizerId;
    @Column(name = "event_id") private UUID eventId;
    @Column(name = "event_title") private String eventTitle;
    @Column(name = "user_name") private String userName;
    @Column(name = "user_email") private String userEmail;
    @Column(name = "registration_id", unique = true) private UUID registrationId;
    private String type;
    private String status;
    private BigDecimal amount;
    private BigDecimal fee;
    @Column(name = "payment_method") private String paymentMethod;
    private String currency;
    private String description;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private JsonNode metadata;
    private String reference;
    @Column(name = "created_at") private Instant createdAt;
    @Column(name = "updated_at") private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (type == null) type = "TICKET_SALE";
        if (status == null) status = "PENDING";
        if (fee == null) fee = BigDecimal.ZERO;
        if (currency == null) currency = "VND";
        if (createdAt == null) createdAt = now;
        if (updatedAt == null) updatedAt = now;
    }

    @PreUpdate
    void onUpdate() { updatedAt = Instant.now(); }
}
