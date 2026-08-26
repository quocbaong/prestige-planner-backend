package com.prestigeplanner.notification.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "broadcasts")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class BroadcastEntity {
    @Id private UUID id;
    @Column(name = "sender_id", nullable = false) private UUID senderId;
    @Column(name = "event_id") private UUID eventId;
    @Column(nullable = false, length = 300) private String title;
    @Column(nullable = false, columnDefinition = "TEXT") private String message;
    @Column(name = "target_group", nullable = false, length = 50) private String targetGroup;
    @Column(name = "sent_count", nullable = false) private int sentCount;
    @Column(nullable = false, length = 20) private String status;
    @Column(name = "scheduled_at") private Instant scheduledAt;
    @Column(name = "sent_at") private Instant sentAt;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
}
