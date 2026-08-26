package com.prestigeplanner.notification.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "email_deliveries")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class EmailDelivery {
    @Id private UUID id;
    @Column(name = "dedupe_key", nullable = false, unique = true, length = 200) private String dedupeKey;
    @Column(name = "to_address", nullable = false, length = 320) private String toAddress;
    @Column(nullable = false, length = 300) private String subject;
    @Column(nullable = false, length = 80) private String template;
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb") private Map<String, Object> payload;
    @Column(nullable = false, length = 20) private String status;
    @Column(nullable = false) private int attempts;
    @Column(name = "last_error", columnDefinition = "TEXT") private String lastError;
    @Column(name = "sent_at") private Instant sentAt;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
}
