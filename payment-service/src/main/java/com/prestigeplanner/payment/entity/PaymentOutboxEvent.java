package com.prestigeplanner.payment.entity;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import java.time.Instant;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "payment_outbox")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentOutboxEvent {
    @Id
    @Column(name = "event_id")
    private UUID eventId;
    @Column(name = "event_type") private String eventType;
    @Column(name = "aggregate_id") private UUID aggregateId;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private JsonNode payload;
    @Column(name = "occurred_at") private Instant occurredAt;
    @Column(name = "published_at") private Instant publishedAt;
    private int attempts;
    @Column(name = "last_error") private String lastError;
    @Column(name = "claimed_at") private Instant claimedAt;
    @Column(name = "claimed_by") private String claimedBy;
    @Column(name = "next_attempt_at") private Instant nextAttemptAt;

    @PrePersist
    void onCreate() {
        if (occurredAt == null) occurredAt = Instant.now();
        if (attempts < 0) attempts = 0;
    }

    @PreUpdate
    void onUpdate() { if (attempts < 0) attempts = 0; }
}
