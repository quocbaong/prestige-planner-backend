package com.prestigeplanner.auth.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.auth.dto.request.*;
import com.prestigeplanner.auth.dto.response.*;
import com.prestigeplanner.auth.entity.Credential;
import com.prestigeplanner.auth.kafka.event.AuthOtpRequestedEvent;
import com.prestigeplanner.auth.kafka.event.KafkaEventEnvelope;
import com.prestigeplanner.auth.kafka.event.UserRegisteredEvent;
import com.prestigeplanner.auth.kafka.event.UserVerificationChangedEvent;
import com.prestigeplanner.auth.repository.AuthOutboxRepository;
import com.prestigeplanner.auth.repository.CredentialRepository;
import com.prestigeplanner.auth.repository.LoginAuditRepository;
import com.prestigeplanner.auth.repository.RefreshSessionRepository;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

@Service
public class AuthApplicationService {
    private static final Duration OTP_TTL = Duration.ofMinutes(5);

    /**
     * Roles a caller may claim through public self-registration. ADMIN is deliberately absent:
     * the only path that mints an ADMIN is
     * {@link com.prestigeplanner.auth.config.AdminBootstrapRunner}, driven by deploy-time
     * environment variables. Widening this set re-opens privilege escalation via
     * POST /api/v1/auth/register.
     */
    public static final java.util.Set<String> ALLOWED_ROLES =
            java.util.Set.of("ORGANIZER", "ATTENDEE");

    private final CredentialRepository credentials;
    private final RefreshSessionRepository sessions;
    private final LoginAuditRepository audits;
    private final AuthOutboxRepository outbox;
    private final PasswordEncoder passwords;
    private final JwtKeyService jwt;
    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final RestClient users;
    private final GoogleTokenVerifier googleVerifier;
    private final long refreshSeconds;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public AuthApplicationService(
            CredentialRepository credentials,
            RefreshSessionRepository sessions,
            LoginAuditRepository audits,
            AuthOutboxRepository outbox,
            PasswordEncoder passwords,
            JwtKeyService jwt,
            StringRedisTemplate redis,
            ObjectMapper json,
            GoogleTokenVerifier googleVerifier,
            @Value("${prestigeplanner.auth.user-service-url}") String userServiceUrl,
            @Value("${prestigeplanner.auth.refresh-token-seconds}") long refreshSeconds) {
        this.credentials = credentials;
        this.sessions = sessions;
        this.audits = audits;
        this.outbox = outbox;
        this.passwords = passwords;
        this.jwt = jwt;
        this.redis = redis;
        this.json = json;
        this.googleVerifier = googleVerifier;
        this.users = RestClient.builder().baseUrl(userServiceUrl).build();
        this.refreshSeconds = refreshSeconds;
    }

    public AuthApplicationService(
            CredentialRepository credentials,
            RefreshSessionRepository sessions,
            LoginAuditRepository audits,
            AuthOutboxRepository outbox,
            PasswordEncoder passwords,
            JwtKeyService jwt,
            StringRedisTemplate redis,
            ObjectMapper json,
            String userServiceUrl,
            long refreshSeconds) {
        this(credentials, sessions, audits, outbox, passwords, jwt, redis, json,
                new com.prestigeplanner.auth.service.impl.GoogleTokenVerifierImpl(""), userServiceUrl, refreshSeconds);
    }

    @Transactional
    public void register(RegisterRequest request) {
        if (credentials.existsEmail(request.getEmail()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Email already exists");
        String role = request.getRole() == null ? "ATTENDEE" : request.getRole().toUpperCase();
        if (!ALLOWED_ROLES.contains(role))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid role");
        UUID userId = UUID.randomUUID();
        Credential credential =
                new Credential(
                        userId,
                        request.getEmail(),
                        passwords.encode(request.getPassword()),
                        role,
                        false,
                        true);
        credentials.insert(credential);
        UUID eventId = UUID.randomUUID();
        outbox.append(
                eventId,
                "UserRegistered",
                userId,
                toJson(
                        envelope(
                                eventId,
                                "UserRegistered",
                                userId,
                                new UserRegisteredEvent(
                                        userId,
                                        request.getEmail(),
                                        role,
                                        request.getFullName(),
                                        request.getCompanyName() == null
                                                ? ""
                                                : request.getCompanyName(),
                                        false))));
        issueOtp("otp:", request.getEmail(), "Xác thực tài khoản Prestige Planner", userId);
    }

    /**
     * Creates an ADMIN out of band, for deploy-time bootstrapping via
     * {@link com.prestigeplanner.auth.config.AdminBootstrapRunner}.
     *
     * <p>This deliberately mirrors {@link #register} minus the OTP: it writes the credential and
     * appends the UserRegistered event to the outbox. The event is not optional -- user-service
     * builds the profile row from it, and token issuance calls user-service for that profile. An
     * ADMIN without the event can authenticate but never receives a token; login fails with 503
     * "User profile is not synchronized yet".
     *
     * <p>The account is created verified and active because it is provisioned out of band and has
     * no OTP to confirm.
     *
     * @return false when an account with this email already exists, so callers stay idempotent
     */
    @Transactional
    public boolean provisionAdmin(String email, String rawPassword) {
        if (credentials.existsEmail(email)) return false;
        UUID userId = UUID.randomUUID();
        credentials.insert(
                new Credential(userId, email, passwords.encode(rawPassword), "ADMIN", true, true));
        UUID eventId = UUID.randomUUID();
        outbox.append(
                eventId,
                "UserRegistered",
                userId,
                toJson(
                        envelope(
                                eventId,
                                "UserRegistered",
                                userId,
                                new UserRegisteredEvent(
                                        userId, email, "ADMIN", "Administrator", "", true))));
        return true;
    }

    public AuthResponse login(LoginRequest request) {
        Credential c = credentials.byEmail(request.getEmail()).orElse(null);
        boolean passwordOk =
                c != null
                        && c.isActive()
                        && passwords.matches(request.getPassword(), c.getPasswordHash());
        boolean verified = passwordOk && c.isVerified();
        // Audit the outcome that actually happened: a correct password on an unverified account
        // yields no tokens, so it is recorded as a failed login, not a success.
        audits.record(request.getEmail(), c == null ? null : c.getUserId(), verified);
        if (!passwordOk) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Bad credentials");
        // An account that never confirmed its OTP must not receive tokens. This is checked after
        // the password so that only a caller who already knows the password can learn that an
        // address is registered-but-unverified.
        if (!verified)
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Tài khoản chưa được xác thực. Vui lòng xác thực email trước khi đăng nhập.");
        return tokens(c);
    }

    @Transactional
    public AuthResponse authenticateWithGoogle(GoogleAuthRequest request) {
        if (request == null || request.getIdToken() == null || request.getIdToken().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "idToken is required");
        }

        GoogleUserClaims claims = googleVerifier.verify(request.getIdToken());
        if (claims == null || claims.email() == null || claims.email().isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "Google account does not contain a valid email");
        }
        if (!claims.emailVerified()) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "Google email is not verified");
        }

        String email = claims.email().trim().toLowerCase();
        Credential credential = credentials.byEmail(email).orElse(null);

        if (credential == null) {
            String role = request.getRole() == null || request.getRole().isBlank()
                    ? "ATTENDEE"
                    : request.getRole().toUpperCase();
            if (!ALLOWED_ROLES.contains(role)) {
                role = "ATTENDEE";
            }

            UUID userId = UUID.randomUUID();
            credential = new Credential(
                    userId,
                    email,
                    passwords.encode(UUID.randomUUID().toString()),
                    role,
                    true,
                    true
            );
            credentials.insert(credential);

            String fullName = claims.name() != null && !claims.name().isBlank()
                    ? claims.name()
                    : email.split("@")[0];

            UUID eventId = UUID.randomUUID();
            outbox.append(
                    eventId,
                    "UserRegistered",
                    userId,
                    toJson(
                            envelope(
                                    eventId,
                                    "UserRegistered",
                                    userId,
                                    new UserRegisteredEvent(
                                            userId,
                                            email,
                                            role,
                                            fullName,
                                            "",
                                            true))));
        } else {
            if (!credential.isActive()) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Tài khoản đã bị vô hiệu hóa");
            }
            if (!credential.isVerified()) {
                credentials.verified(email);
                credential.setVerified(true);
                UUID id = UUID.randomUUID();
                outbox.append(
                        id,
                        "UserVerificationChanged",
                        credential.getUserId(),
                        toJson(
                                envelope(
                                        id,
                                        "UserVerificationChanged",
                                        credential.getUserId(),
                                        new UserVerificationChangedEvent(credential.getUserId(), true))));
            }
        }

        audits.record(email, credential.getUserId(), true);
        String displayName = claims.name() != null && !claims.name().isBlank()
                ? claims.name()
                : email.split("@")[0];
        return tokensWithFallback(credential, displayName);
    }

    @Transactional
    public AuthResponse refresh(String raw) {
        String hash = hash(raw);
        UUID userId =
                sessions.validUser(hash, raw)
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.UNAUTHORIZED, "Invalid refresh token"));
        Credential c =
                credentials
                        .byId(userId)
                        .filter(Credential::isActive)
                        .filter(Credential::isVerified)
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.UNAUTHORIZED, "Invalid refresh token"));
        sessions.revokeToken(hash, raw);
        return tokens(c);
    }

    @Transactional
    public void logout(UUID userId) {
        if (userId != null) sessions.revokeUser(userId);
    }

    @Transactional
    public void verifyOtp(VerifyOtpRequest request) {
        requireOtp("otp:", request.getEmail(), request.getOtp());
        Credential c =
                credentials
                        .byEmail(request.getEmail())
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.NOT_FOUND, "User not found"));
        credentials.verified(request.getEmail());
        UUID id = UUID.randomUUID();
        outbox.append(
                id,
                "UserVerificationChanged",
                c.getUserId(),
                toJson(
                        envelope(
                                id,
                                "UserVerificationChanged",
                                c.getUserId(),
                                new UserVerificationChangedEvent(c.getUserId(), true))));
        redis.delete("otp:" + request.getEmail());
    }

    @Transactional
    public void resendOtp(String email) {
        Credential c =
                credentials
                        .byEmail(email)
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.NOT_FOUND, "User not found"));
        if (c.isVerified())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Account already verified");
        issueOtp("otp:", email, "Gửi lại mã xác thực Prestige Planner", c.getUserId());
    }

    @Transactional
    public void forgotPassword(String email) {
        credentials
                .byEmail(email)
                .orElseThrow(
                        () ->
                                new ResponseStatusException(
                                        HttpStatus.NOT_FOUND, "Account does not exist"));
        issueOtp("reset_otp:", email, "Yêu cầu khôi phục mật khẩu Prestige Planner");
    }

    public void verifyResetOtp(VerifyOtpRequest request) {
        requireOtp("reset_otp:", request.getEmail(), request.getOtp());
    }

    @Transactional
    public void resetPassword(ResetPasswordRequest request) {
        requireOtp("reset_otp:", request.getEmail(), request.getOtp());
        Credential c =
                credentials
                        .byEmail(request.getEmail())
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.NOT_FOUND, "Account does not exist"));
        credentials.password(c.getUserId(), passwords.encode(request.getNewPassword()));
        sessions.revokeUser(c.getUserId());
        redis.delete("reset_otp:" + request.getEmail());
    }

    private AuthResponse tokens(Credential c) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String refresh = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        sessions.create(
                UUID.randomUUID(),
                c.getUserId(),
                hash(refresh),
                Instant.now().plusSeconds(refreshSeconds));
        UserResponse profile = loadProfile(c);
        if (!profile.getIsVerified().equals(c.isVerified()))
            profile =
                    new UserResponse(
                            profile.getId(),
                            profile.getEmail(),
                            profile.getFullName(),
                            profile.getRole(),
                            c.isVerified(),
                            profile.getPhone(),
                            profile.getWebsite(),
                            profile.getAddress());
        return new AuthResponse(jwt.accessToken(c, profile.getFullName()), refresh, profile);
    }

    private AuthResponse tokensWithFallback(Credential c, String fallbackFullName) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String refresh = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        sessions.create(
                UUID.randomUUID(),
                c.getUserId(),
                hash(refresh),
                Instant.now().plusSeconds(refreshSeconds));
        UserResponse profile;
        try {
            profile = loadProfile(c);
        } catch (Exception e) {
            profile = new UserResponse(
                    c.getUserId(),
                    c.getEmail(),
                    fallbackFullName != null && !fallbackFullName.isBlank() ? fallbackFullName : c.getEmail().split("@")[0],
                    c.getRole(),
                    c.isVerified(),
                    null,
                    null,
                    null);
        }
        if (!profile.getIsVerified().equals(c.isVerified())) {
            profile =
                    new UserResponse(
                            profile.getId(),
                            profile.getEmail(),
                            profile.getFullName(),
                            profile.getRole(),
                            c.isVerified(),
                            profile.getPhone(),
                            profile.getWebsite(),
                            profile.getAddress());
        }
        return new AuthResponse(jwt.accessToken(c, profile.getFullName()), refresh, profile);
    }

    private UserResponse loadProfile(Credential credential) {
        Exception last = null;
        for (int attempt = 0; attempt < 30; attempt++) {
            try {
                UserResponse profile =
                        users.get()
                                .uri("/internal/users/{id}", credential.getUserId())
                                .retrieve()
                                .body(UserResponse.class);
                if (profile != null) return profile;
            } catch (Exception error) {
                last = error;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE, "User profile is not synchronized yet", last);
    }

    private void issueOtp(String prefix, String email, String subject) {
        UUID aggregateId = credentials.byEmail(email).map(Credential::getUserId).orElse(null);
        issueOtp(prefix, email, subject, aggregateId);
    }

    private void issueOtp(String prefix, String email, String subject, UUID aggregateId) {
        String otp = String.format("%06d", random.nextInt(1_000_000));
        redis.opsForValue().set(prefix + email, otp, OTP_TTL);
        if (aggregateId == null) throw new IllegalStateException("Credential missing for OTP request");
        UUID eventId = UUID.randomUUID();
        String generation = UUID.randomUUID().toString();
        String otpType = prefix.startsWith("reset_") ? "password-reset" : "registration";
        outbox.append(
                eventId,
                "auth.otp.requested",
                aggregateId,
                toJson(
                        envelope(
                                eventId,
                                "auth.otp.requested",
                                aggregateId,
                                new AuthOtpRequestedEvent(
                                        email,
                                        otp,
                                        subject,
                                        subject,
                                        "Mã OTP của bạn có hiệu lực trong 5 phút.",
                                        OTP_TTL.toMinutes(),
                                        otpType,
                                        generation))));
    }

    private void requireOtp(String prefix, String email, String otp) {
        if (!otp.equals(redis.opsForValue().get(prefix + email)))
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Mã OTP không chính xác hoặc đã hết hạn");
    }

    private String hash(String value) {
        try {
            return Base64.getEncoder()
                    .encodeToString(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String toJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private KafkaEventEnvelope<Object> envelope(
            UUID eventId, String type, UUID aggregateId, Object payload) {
        return new KafkaEventEnvelope<>(
                eventId,
                type,
                "v1",
                Instant.now().toString(),
                "auth-service",
                eventId.toString(),
                aggregateId,
                payload);
    }
}
