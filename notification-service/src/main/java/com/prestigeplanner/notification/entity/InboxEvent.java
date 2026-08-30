package com.prestigeplanner.notification.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "notification_inbox")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class InboxEvent {
    @Id @Column(name = "event_id") private UUID eventId;
    @Column(name = "event_type", nullable = false) private String eventType;
    @Column(name = "correlation_id", nullable = false) private String correlationId;
    @Column(name = "delivery_count", nullable = false) private int deliveryCount;
    @Column(name = "received_at", nullable = false) private Instant receivedAt;
}
