package com.prestigeplanner.notification.service;

import com.prestigeplanner.notification.entity.OtpChallenge;
import com.prestigeplanner.notification.repository.OtpChallengeRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * The plaintext code must exist nowhere but the return value of {@link OtpChallengeService#mint}.
 * What gets stored, and what a rejected caller is allowed to learn, is what these tests pin down.
 */
@ExtendWith(MockitoExtension.class)
class OtpChallengeServiceTest {
    private static final int MAX_ATTEMPTS = 5;
    private static final long COOLDOWN_SECONDS = 60;

    private static final BCryptPasswordEncoder ENCODER = new BCryptPasswordEncoder();

    @Mock OtpChallengeRepository challenges;

    private OtpChallengeService service() {
        return new OtpChallengeService(challenges, MAX_ATTEMPTS, COOLDOWN_SECONDS);
    }

    private static OtpChallenge challenge(
            String otpType, String hash, int attempts, Instant createdAt, Instant expiresAt) {
        return OtpChallenge.builder()
                .id(UUID.randomUUID())
                .email("user@example.test")
                .otpType(otpType)
                .otpHash(hash)
                .attempts(attempts)
                .createdAt(createdAt)
                .expiresAt(expiresAt)
                .build();
    }

    private static OtpChallenge liveChallenge(String otpType, String code) {
        return challenge(otpType, ENCODER.encode(code), 0, Instant.now(), Instant.now().plusSeconds(300));
    }

    private void givenActive(OtpChallenge challenge) {
        when(challenges.findFirstByEmailAndOtpTypeAndConsumedAtIsNullOrderByCreatedAtDesc(anyString(), anyString()))
                .thenReturn(Optional.of(challenge));
    }

    // ---- mint ----

    @Test
    void mintReturnsTheCodeButStoresOnlyItsHash() {
        ArgumentCaptor<OtpChallenge> stored = ArgumentCaptor.forClass(OtpChallenge.class);

        Optional<String> minted = service().mint("User@Example.test", "registration", 5);

        verify(challenges).save(stored.capture());
        String code = minted.orElseThrow();
        assertThat(code).matches("\\d{6}");
        assertThat(stored.getValue().getOtpHash()).isNotEqualTo(code);
        assertThat(ENCODER.matches(code, stored.getValue().getOtpHash())).isTrue();
        // Normalised at mint time so the later verify call finds it whatever case it is given.
        assertThat(stored.getValue().getEmail()).isEqualTo("user@example.test");
        assertThat(stored.getValue().getAttempts()).isZero();
        assertThat(stored.getValue().getConsumedAt()).isNull();
    }

    @Test
    void mintInsideResendCooldownIssuesNothing() {
        givenActive(challenge("registration", "some-hash", 0, Instant.now(), Instant.now().plusSeconds(300)));

        assertThat(service().mint("user@example.test", "registration", 5)).isEmpty();

        verify(challenges, never()).save(any());
    }

    @Test
    void mintAfterCooldownSupersedesThePreviousCode() {
        OtpChallenge previous =
                challenge(
                        "registration",
                        "some-hash",
                        0,
                        Instant.now().minusSeconds(300),
                        Instant.now().plusSeconds(300));
        givenActive(previous);

        assertThat(service().mint("user@example.test", "registration", 5)).isPresent();

        // The old code has to stop working the moment a new one is mailed.
        assertThat(previous.getConsumedAt()).isNotNull();
        verify(challenges, times(2)).save(any());
    }

    // ---- verify ----

    @Test
    void verifyAcceptsTheCodeAndConsumesItForSingleUseFlows() {
        OtpChallenge active = liveChallenge("registration", "123456");
        givenActive(active);

        assertThatCode(() -> service().verify("USER@example.test", "registration", "123456", true))
                .doesNotThrowAnyException();

        assertThat(active.getConsumedAt()).isNotNull();
        assertThat(active.getAttempts()).isZero();
    }

    @Test
    void verifyWithoutConsumingLeavesTheCodeForTheResetThatImmediatelyFollows() {
        OtpChallenge active = liveChallenge("password-reset", "654321");
        givenActive(active);
        OtpChallengeService service = service();

        // verify-reset-otp: checks only.
        assertThatCode(() -> service.verify("user@example.test", "password-reset", "654321", false))
                .doesNotThrowAnyException();
        assertThat(active.getConsumedAt()).isNull();

        // reset-password, moments later, with the same code. Consuming in the step above would have
        // made this call fail and left the user unable to reset anything.
        assertThatCode(() -> service.verify("user@example.test", "password-reset", "654321", true))
                .doesNotThrowAnyException();
        assertThat(active.getConsumedAt()).isNotNull();
    }

    @Test
    void verifyRejectsAWrongCodeWith400AndCountsTheAttempt() {
        OtpChallenge active = liveChallenge("registration", "123456");
        givenActive(active);

        ResponseStatusException ex =
                assertThrows(
                        ResponseStatusException.class,
                        () -> service().verify("user@example.test", "registration", "000000", true));

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(active.getAttempts()).isEqualTo(1);
        assertThat(active.getConsumedAt()).isNull();
    }

    @Test
    void verifyLocksWith429AfterTooManyAttempts() {
        OtpChallenge active =
                challenge(
                        "registration",
                        ENCODER.encode("123456"),
                        MAX_ATTEMPTS,
                        Instant.now(),
                        Instant.now().plusSeconds(300));
        givenActive(active);

        ResponseStatusException ex =
                assertThrows(
                        ResponseStatusException.class,
                        () -> service().verify("user@example.test", "registration", "123456", true));

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        // Not even the correct code gets through once the challenge is locked.
        verify(challenges, never()).save(any());
    }

    @Test
    void verifyRejectsAnExpiredCodeAndRetiresIt() {
        OtpChallenge active =
                challenge(
                        "registration",
                        ENCODER.encode("123456"),
                        0,
                        Instant.now().minusSeconds(600),
                        Instant.now().minusSeconds(60));
        givenActive(active);

        ResponseStatusException ex =
                assertThrows(
                        ResponseStatusException.class,
                        () -> service().verify("user@example.test", "registration", "123456", true));

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(active.getConsumedAt()).isNotNull();
    }

    @Test
    void verifyTreatsAMissingCodeAsRejectedRatherThanACrash() {
        givenActive(liveChallenge("registration", "123456"));

        ResponseStatusException ex =
                assertThrows(
                        ResponseStatusException.class,
                        () -> service().verify("user@example.test", "registration", null, true));

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void verifyRejectsWhenNoChallengeIsLive() {
        ResponseStatusException ex =
                assertThrows(
                        ResponseStatusException.class,
                        () -> service().verify("user@example.test", "registration", "123456", true));

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
