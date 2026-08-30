package com.prestigeplanner.auth.repository;

import com.prestigeplanner.auth.entity.LoginAudit;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.UUID;

public interface LoginAuditRepository extends JpaRepository<LoginAudit, Long> {
    default void record(String email, UUID userId, boolean succeeded) {
        save(LoginAudit.builder()
                .email(email)
                .userId(userId)
                .succeeded(succeeded)
                .occurredAt(Instant.now())
                .build());
    }
}
