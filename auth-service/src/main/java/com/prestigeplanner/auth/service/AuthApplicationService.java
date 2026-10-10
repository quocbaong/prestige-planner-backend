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
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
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
     * OTP families. These strings travel in the outbox payload and come back on the verify call, so
     * auth-service and notification-service have to agree on them character for character.
     */
    private static final String REGISTRATION_OTP_TYPE = "registration";
    private static final String PASSWORD_RESET_OTP_TYPE = "password-reset";

    /**
     * The single answer for every rejected code -- wrong, expired, or no such account. Kept
     * deliberately indistinguishable so the endpoint cannot be used to enumerate addresses.
     */
    private static final String OTP_REJECTED = "Mã OTP không chính xác hoặc đã hết hạn";
    private static final String OTP_LOCKED = "Bạn đã nhập sai quá nhiều lần. Vui lòng yêu cầu mã mới.";
    /** Distinct from {@link #OTP_REJECTED}: our own outage must not be reported as a wrong code. */
    private static final String OTP_UNAVAILABLE = "Không kiểm tra được mã OTP, vui lòng thử lại sau";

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
    private final ObjectMapper json;
    private final RestClient users;
    private final RestClient notifications;
    private final String notificationToken;
    private final long refreshSeconds;
    private final SecureRandom random = new SecureRandom();

    /** Spring wires this one; the public overload below lets unit tests inject stubbed clients. */
    @Autowired
    public AuthApplicationService(
            CredentialRepository credentials,
            RefreshSessionRepository sessions,
            LoginAuditRepository audits,
            AuthOutboxRepository outbox,
            PasswordEncoder passwords,
            JwtKeyService jwt,
            ObjectMapper json,
            @Value("${prestigeplanner.auth.user-service-url}") String userServiceUrl,
            @Value("${prestigeplanner.auth.notification-service-url}") String notificationServiceUrl,
            @Value("${prestigeplanner.auth.notification-internal-token}") String notificationToken,
            @Value("${prestigeplanner.auth.refresh-token-seconds}") long refreshSeconds) {
        this(
                credentials,
                sessions,
                audits,
                outbox,
                passwords,
                jwt,
                json,
                RestClient.builder().baseUrl(userServiceUrl).build(),
                RestClient.builder().baseUrl(notificationServiceUrl).build(),
                notificationToken,
                refreshSeconds);
    }

    public AuthApplicationService(
            CredentialRepository credentials,
            RefreshSessionRepository sessions,
            LoginAuditRepository audits,
            AuthOutboxRepository outbox,
            PasswordEncoder passwords,
            JwtKeyService jwt,
            ObjectMapper json,
            RestClient users,
            RestClient notifications,
            String notificationToken,
            long refreshSeconds) {
        this.credentials = credentials;
        this.sessions = sessions;
        this.audits = audits;
        this.outbox = outbox;
        this.passwords = passwords;
        this.jwt = jwt;
        this.json = json;
        this.users = users;
        this.notifications = notifications;
        this.notificationToken = notificationToken;
        this.refreshSeconds = refreshSeconds;
    }

    @Transactional
    public void register(RegisterRequest request) {
        // A taken address answers exactly like a fresh one, for the same reason as resendOtp: a 409
        // here would hand an enumerating caller the address list one guess at a time. The owner keeps
        // their credential and nothing is mailed, since a registration code would only reach the
        // person who already holds the account.
        if (credentials.existsEmail(request.getEmail())) {
            return;
        }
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
        issueOtp(
                REGISTRATION_OTP_TYPE,
                request.getEmail(),
                "Xác thực tài khoản Prestige Planner",
                userId);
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
        // Verified before the account is looked up, and consumed here so a code cannot be replayed.
        // A wrong code and an unknown address therefore produce the same answer.
        requireOtp(REGISTRATION_OTP_TYPE, request.getEmail(), request.getOtp(), true);
        Credential c =
                credentials
                        .byEmail(request.getEmail())
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.BAD_REQUEST, OTP_REJECTED));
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
    }

    @Transactional
    public void resendOtp(String email) {
        // Always succeeds: "no such account" and "already verified" are exactly what an
        // enumerating caller wants to learn, so neither is reported. Nothing is sent either way.
        credentials
                .byEmail(email)
                .filter(c -> !c.isVerified())
                .ifPresent(
                        c ->
                                issueOtp(
                                        REGISTRATION_OTP_TYPE,
                                        email,
                                        "Gửi lại mã xác thực Prestige Planner",
                                        c.getUserId()));
    }

    @Transactional
    public void forgotPassword(String email) {
        // Always succeeds, for the same reason as resendOtp.
        credentials
                .byEmail(email)
                .ifPresent(
                        c ->
                                issueOtp(
                                        PASSWORD_RESET_OTP_TYPE,
                                        email,
                                        "Yêu cầu khôi phục mật khẩu Prestige Planner",
                                        c.getUserId()));
    }

    public void verifyResetOtp(VerifyOtpRequest request) {
        // consume=false on purpose: this endpoint only checks the code, and resetPassword below
        // checks it again -- consuming here would leave the reset that inevitably follows broken.
        requireOtp(PASSWORD_RESET_OTP_TYPE, request.getEmail(), request.getOtp(), false);
    }

    @Transactional
    public void resetPassword(ResetPasswordRequest request) {
        requireOtp(PASSWORD_RESET_OTP_TYPE, request.getEmail(), request.getOtp(), true);
        Credential c =
                credentials
                        .byEmail(request.getEmail())
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.BAD_REQUEST, OTP_REJECTED));
        credentials.password(c.getUserId(), passwords.encode(request.getNewPassword()));
        sessions.revokeUser(c.getUserId());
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

    /**
     * Asks notification-service to mint and deliver a code. Nothing here knows the plaintext: the
     * event carries only what to say, and the code exists solely as a bcrypt hash in
     * notification_db until it is spent.
     */
    private void issueOtp(String otpType, String email, String subject, UUID aggregateId) {
        if (aggregateId == null) throw new IllegalStateException("Credential missing for OTP request");
        UUID eventId = UUID.randomUUID();
        String generation = UUID.randomUUID().toString();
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
                                        subject,
                                        subject,
                                        "Mã OTP của bạn có hiệu lực trong "
                                                + OTP_TTL.toMinutes()
                                                + " phút.",
                                        OTP_TTL.toMinutes(),
                                        otpType,
                                        generation))));
    }

    /**
     * Delegates the comparison to notification-service, which holds the hash, and re-raises its
     * verdict. 429 (too many attempts) and 400 (rejected) pass through unchanged; anything else --
     * including a 403 from a misconfigured token -- is our own outage, not a wrong code, so it
     * surfaces as 503 rather than masquerading as an OTP failure.
     */
    private void requireOtp(String otpType, String email, String otp, boolean consume) {
        try {
            notifications
                    .post()
                    .uri("/internal/notifications/otp/verify")
                    .header("X-Notification-Internal-Token", notificationToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(
                            Map.of(
                                    "email", email,
                                    "otpType", otpType,
                                    "otp", otp == null ? "" : otp,
                                    "consume", consume))
                    .retrieve()
                    .toBodilessEntity();
        } catch (HttpClientErrorException error) {
            int status = error.getStatusCode().value();
            if (status == HttpStatus.TOO_MANY_REQUESTS.value())
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, OTP_LOCKED);
            if (status == HttpStatus.BAD_REQUEST.value())
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, OTP_REJECTED);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, OTP_UNAVAILABLE, error);
        } catch (RestClientException error) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, OTP_UNAVAILABLE, error);
        }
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
