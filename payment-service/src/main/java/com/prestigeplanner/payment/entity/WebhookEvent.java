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
 * A webhook this service has received, keyed by the gateway's own event id.
 *
 * <p>Written by {@code PaymentWebhookRepository.insertIfNew} with a native {@code ON CONFLICT DO NOTHING},
 * which is the only insert path: the entity exists so the table participates in the JPA persistence
 * contract and so a row can be read back, not because anybody saves it through Hibernate.
 */
@Entity
@Table(name = "webhook_events")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WebhookEvent {
    @Id private UUID id;
    private String provider;
    @Column(name = "provider_event_id", nullable = false) private String providerEventId;
    @Column(name = "order_code") private String orderCode;
    private BigDecimal amount;
    private String status;
    private String outcome;
    @Column(name = "received_at") private Instant receivedAt;

    @PrePersist
    void onCreate() {
        if (receivedAt == null) receivedAt = Instant.now();
    }
}
