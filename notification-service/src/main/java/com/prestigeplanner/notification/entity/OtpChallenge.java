package com.prestigeplanner.notification.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "otp_challenges")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class OtpChallenge {
    @Id private UUID id;
    @Column(nullable = false, length = 320) private String email;
    @Column(name = "otp_type", nullable = false, length = 40) private String otpType;
    @Column(name = "otp_hash", nullable = false, length = 100) private String otpHash;
    @Column(nullable = false) private int attempts;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "expires_at", nullable = false) private Instant expiresAt;
    @Column(name = "consumed_at") private Instant consumedAt;
}
