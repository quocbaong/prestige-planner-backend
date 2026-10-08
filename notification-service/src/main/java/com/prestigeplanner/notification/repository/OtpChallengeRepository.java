package com.prestigeplanner.notification.repository;

import com.prestigeplanner.notification.entity.OtpChallenge;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface OtpChallengeRepository extends JpaRepository<OtpChallenge, UUID> {
    Optional<OtpChallenge> findFirstByEmailAndOtpTypeAndConsumedAtIsNullOrderByCreatedAtDesc(
            String email, String otpType);
}
