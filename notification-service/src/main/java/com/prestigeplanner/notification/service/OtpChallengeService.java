package com.prestigeplanner.notification.service;

import com.prestigeplanner.notification.entity.OtpChallenge;
import com.prestigeplanner.notification.repository.OtpChallengeRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Owns the OTP lifecycle. The plaintext code exists only inside this service: {@link #mint} hands
 * it straight to the email body, and only its bcrypt hash is persisted. A reader of notification_db
 * -- or of any Kafka topic -- therefore cannot recover a live code.
 *
 * <p>auth-service no longer stores OTPs at all; it calls {@link #verify} over the internal API.
 */
@Slf4j
@Service
public class OtpChallengeService {
    private static final String OTP_REJECTED = "Mã OTP không chính xác hoặc đã hết hạn";
    private static final String OTP_LOCKED = "Bạn đã nhập sai quá nhiều lần. Vui lòng yêu cầu mã mới.";

    private final OtpChallengeRepository challenges;
    // Same encoder as auth-service's PasswordEncoder bean (a plain BCryptPasswordEncoder), so a hash
    // written here is comparable there without any {bcrypt} prefix negotiation.
    private final PasswordEncoder encoder = new BCryptPasswordEncoder();
    private final SecureRandom random = new SecureRandom();
    private final int maxAttempts;
    private final long resendCooldownSeconds;

    public OtpChallengeService(
            OtpChallengeRepository challenges,
            @Value("${prestigeplanner.notification.otp.max-attempts:5}") int maxAttempts,
            @Value("${prestigeplanner.notification.otp.resend-cooldown-seconds:60}") long resendCooldownSeconds) {
        this.challenges = challenges;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.resendCooldownSeconds = Math.max(0, resendCooldownSeconds);
    }

    /**
     * Issues a fresh code and returns the plaintext for the email body.
     *
     * @return empty when the caller is still inside the resend cooldown and no mail should be sent
     */
    @Transactional
    public Optional<String> mint(String rawEmail, String otpType, long ttlMinutes) {
        String email = normalize(rawEmail);
        Instant now = Instant.now();
        Optional<OtpChallenge> active = active(email, otpType);
        if (active.isPresent()) {
            Instant createdAt = active.get().getCreatedAt();
            if (createdAt != null && createdAt.plusSeconds(resendCooldownSeconds).isAfter(now)) {
                log.info("otp resend throttled email={} otpType={}", email, otpType);
                return Optional.empty();
            }
            // A resend supersedes the previous code: it must stop working as soon as a new one is sent.
            active.get().setConsumedAt(now);
            challenges.save(active.get());
        }
        String otp = String.format("%06d", random.nextInt(1_000_000));
        challenges.save(
                OtpChallenge.builder()
                        .id(UUID.randomUUID())
                        .email(email)
                        .otpType(otpType)
                        .otpHash(encoder.encode(otp))
                        .attempts(0)
                        .createdAt(now)
                        .expiresAt(now.plus(Duration.ofMinutes(Math.max(1, ttlMinutes))))
                        .build());
        return Optional.of(otp);
    }

    /**
     * @param consume true for single-use flows (registration, reset-password), false for
     *     verify-reset-otp, which the UI calls immediately before reset-password with the same code
     */
    // noRollbackFor: a rejected code is a business outcome, not a failed transaction. Without it the
    // ResponseStatusException below rolls back the attempt counter, so it can never reach
    // maxAttempts and the lockout never fires -- the whole point of counting attempts.
    @Transactional(noRollbackFor = ResponseStatusException.class)
    public void verify(String rawEmail, String otpType, String otp, boolean consume) {
        String email = normalize(rawEmail);
        OtpChallenge challenge =
                active(email, otpType)
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, OTP_REJECTED));
        Instant now = Instant.now();
        if (challenge.getExpiresAt().isBefore(now)) {
            challenge.setConsumedAt(now);
            challenges.save(challenge);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, OTP_REJECTED);
        }
        if (challenge.getAttempts() >= maxAttempts) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, OTP_LOCKED);
        }
        if (otp == null || otp.isBlank() || !encoder.matches(otp, challenge.getOtpHash())) {
            challenge.setAttempts(challenge.getAttempts() + 1);
            challenges.save(challenge);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, OTP_REJECTED);
        }
        if (consume) {
            challenge.setConsumedAt(now);
            challenges.save(challenge);
        }
    }

    private Optional<OtpChallenge> active(String email, String otpType) {
        return challenges.findFirstByEmailAndOtpTypeAndConsumedAtIsNullOrderByCreatedAtDesc(email, otpType);
    }

    private static String normalize(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }
}
