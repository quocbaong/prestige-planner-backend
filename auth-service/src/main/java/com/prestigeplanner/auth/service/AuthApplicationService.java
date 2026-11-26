package com.prestigeplanner.auth.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.auth.dto.request.*;
import com.prestigeplanner.auth.dto.response.*;
import com.prestigeplanner.auth.entity.Credential;
import com.prestigeplanner.auth.entity.RefreshSession;
import com.prestigeplanner.auth.kafka.event.AuthOtpRequestedEvent;
import com.prestigeplanner.auth.kafka.event.KafkaEventEnvelope;
import com.prestigeplanner.auth.kafka.event.UserRegisteredEvent;
import com.prestigeplanner.auth.kafka.event.UserVerificationChangedEvent;
import com.prestigeplanner.auth.kafka.event.UserRoleChangedEvent;
import com.prestigeplanner.auth.kafka.event.UserStatusChangedEvent;
import com.prestigeplanner.auth.repository.AuthOutboxRepository;
import com.prestigeplanner.auth.repository.CredentialRepository;
import com.prestigeplanner.auth.repository.LoginAuditRepository;
import com.prestigeplanner.auth.repository.RefreshSessionRepository;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.net.ConnectException;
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

    /** What login answers when user-service has no profile for an account we know exists. */
    private static final String PROFILE_UNAVAILABLE = "User profile is not synchronized yet";

    /** Mirrors the application.yml defaults, so a test-wired service behaves like a deployed one. */
    private static final long DEFAULT_PROFILE_WAIT_MS = 1000;
    private static final long DEFAULT_PROFILE_RETRY_INTERVAL_MS = 200;

    /**
     * Role assigned to every new account created through public registration or Google sign-up.
     * Requested roles are ignored; privileged roles must be granted through authorized paths.
     */
    private static final String PUBLIC_REGISTRATION_ROLE = "ATTENDEE";

    private final CredentialRepository credentials;
    private final RefreshSessionRepository sessions;
    private final LoginAuditRepository audits;
    private final AuthOutboxRepository outbox;
    private final PasswordEncoder passwords;
    private final JwtKeyService jwt;
    private final ObjectMapper json;
    private final TransactionOperations transactions;
    private final RestClient users;
    private final RestClient notifications;
    private final String notificationToken;
    private final GoogleTokenVerifier googleVerifier;
    private final long refreshSeconds;
    /** Total budget for waiting on user-service at login -- see {@link #loadProfile}. */
    private final long profileWaitMs;
    /** Gap between those attempts. */
    private final long profileRetryIntervalMs;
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
            TransactionOperations transactions,
            GoogleTokenVerifier googleVerifier,
            @Value("${prestigeplanner.auth.user-service-url}") String userServiceUrl,
            @Value("${prestigeplanner.auth.notification-service-url}") String notificationServiceUrl,
            @Value("${prestigeplanner.auth.notification-internal-token}") String notificationToken,
            @Value("${prestigeplanner.auth.refresh-token-seconds}") long refreshSeconds,
            @Value("${prestigeplanner.clients.connect-timeout-ms:1000}") long connectTimeoutMs,
            @Value("${prestigeplanner.clients.read-timeout-ms:2000}") long readTimeoutMs,
            @Value("${prestigeplanner.auth.profile-wait-ms:1000}") long profileWaitMs,
            @Value("${prestigeplanner.auth.profile-retry-interval-ms:200}")
                    long profileRetryIntervalMs) {
        this(
                credentials,
                sessions,
                audits,
                outbox,
                passwords,
                jwt,
                json,
                transactions,
                RestClient.builder()
                        .baseUrl(userServiceUrl)
                        .requestFactory(withTimeouts(connectTimeoutMs, readTimeoutMs))
                        .build(),
                RestClient.builder()
                        .baseUrl(notificationServiceUrl)
                        .requestFactory(withTimeouts(connectTimeoutMs, readTimeoutMs))
                        .build(),
                notificationToken,
                googleVerifier,
                refreshSeconds,
                profileWaitMs,
                profileRetryIntervalMs);
    }

    /**
     * The seam tests use: clients they build themselves, carrying their own timeouts, and the same
     * wait policy application.yml defaults to.
     */
    public AuthApplicationService(
            CredentialRepository credentials,
            RefreshSessionRepository sessions,
            LoginAuditRepository audits,
            AuthOutboxRepository outbox,
            PasswordEncoder passwords,
            JwtKeyService jwt,
            ObjectMapper json,
            TransactionOperations transactions,
            RestClient users,
            RestClient notifications,
            String notificationToken,
            long refreshSeconds) {
        this(
                credentials,
                sessions,
                audits,
                outbox,
                passwords,
                jwt,
                json,
                transactions,
                users,
                notifications,
                notificationToken,
                new com.prestigeplanner.auth.service.impl.GoogleTokenVerifierImpl(""),
                refreshSeconds,
                DEFAULT_PROFILE_WAIT_MS,
                DEFAULT_PROFILE_RETRY_INTERVAL_MS);
    }

    public AuthApplicationService(
            CredentialRepository credentials,
            RefreshSessionRepository sessions,
            LoginAuditRepository audits,
            AuthOutboxRepository outbox,
            PasswordEncoder passwords,
            JwtKeyService jwt,
            ObjectMapper json,
            TransactionOperations transactions,
            RestClient users,
            RestClient notifications,
            String notificationToken,
            GoogleTokenVerifier googleVerifier,
            long refreshSeconds) {
        this(
                credentials,
                sessions,
                audits,
                outbox,
                passwords,
                jwt,
                json,
                transactions,
                users,
                notifications,
                notificationToken,
                googleVerifier,
                refreshSeconds,
                DEFAULT_PROFILE_WAIT_MS,
                DEFAULT_PROFILE_RETRY_INTERVAL_MS);
    }

    /** The only place the fields are assigned; the two public constructors differ only in inputs. */
    private AuthApplicationService(
            CredentialRepository credentials,
            RefreshSessionRepository sessions,
            LoginAuditRepository audits,
            AuthOutboxRepository outbox,
            PasswordEncoder passwords,
            JwtKeyService jwt,
            ObjectMapper json,
            TransactionOperations transactions,
            RestClient users,
            RestClient notifications,
            String notificationToken,
            GoogleTokenVerifier googleVerifier,
            long refreshSeconds,
            long profileWaitMs,
            long profileRetryIntervalMs) {
        this.credentials = credentials;
        this.sessions = sessions;
        this.audits = audits;
        this.outbox = outbox;
        this.passwords = passwords;
        this.jwt = jwt;
        this.json = json;
        this.transactions = transactions;
        this.users = users;
        this.notifications = notifications;
        this.notificationToken = notificationToken;
        this.googleVerifier = googleVerifier;
        this.refreshSeconds = refreshSeconds;
        this.profileWaitMs = profileWaitMs;
        this.profileRetryIntervalMs = profileRetryIntervalMs;
    }

    /**
     * A bare {@code RestClient} has no timeout at all, which is what made the old profile wait a
     * floor rather than a ceiling: a peer that accepted the connection and then hung blocked each
     * attempt forever. {@code SimpleClientHttpRequestFactory} ships with spring-web, so this needs no
     * new dependency.
     */
    private static ClientHttpRequestFactory withTimeouts(long connectTimeoutMs, long readTimeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(connectTimeoutMs));
        factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        return factory;
    }

    @Transactional
    public void register(RegisterRequest request) {
        // A taken address answers exactly like a fresh one, for the same reason as resendOtp: a 409
        // here would hand an enumerating caller the address list one guess at a time. The owner keeps
        // their credential and password. A verified account is mailed nothing; an account that never
        // confirmed its OTP gets a fresh code, exactly as resendOtp would - otherwise someone who
        // closed the OTP screen could never finish signing up (found on prod 2026-11-26). The mail
        // only reaches the address owner, and notification-service's resend cooldown still applies.
        if (credentials.existsEmail(request.getEmail())) {
            resendOtp(request.getEmail());
            return;
        }
        String role = PUBLIC_REGISTRATION_ROLE;
        UUID userId = UUID.randomUUID();
        Credential credential =
                new Credential(
                        userId,
                        request.getEmail(),
                        passwords.encode(request.getPassword()),
                        role,
                        false,
                        true,
                        // The name is already in hand here -- no reason to make login fetch it later.
                        request.getFullName());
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
     * builds the profile row from it, and login reads that profile. An ADMIN without the event can
     * authenticate but never completes a login; it fails with 503 "User profile is not synchronized
     * yet" once the profile wait is spent.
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
                new Credential(
                        userId,
                        email,
                        passwords.encode(rawPassword),
                        "ADMIN",
                        true,
                        true,
                        "Administrator"));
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

    /**
     * The one remaining caller of user-service -- and it does so with no transaction open, because
     * this method is deliberately not {@code @Transactional}.
     */
    public AuthResponse login(LoginRequest request) {
        Credential c = credentials.byEmail(request.getEmail()).orElse(null);
        boolean passwordOk =
                c != null
                        && passwords.matches(request.getPassword(), c.getPasswordHash());
        boolean verified = passwordOk && c.isActive() && c.isVerified();
        // Audit the outcome that actually happened: a correct password on an unverified account
        // yields no tokens, so it is recorded as a failed login, not a success.
        audits.record(request.getEmail(), c == null ? null : c.getUserId(), verified);
        if (!passwordOk) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Bad credentials");
        if (!c.isActive())
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Tài khoản đã bị khóa. Vui lòng liên hệ quản trị viên.");
        // An account that never confirmed its OTP must not receive tokens. This is checked after
        // the password so that only a caller who already knows the password can learn that an
        // address is registered-but-unverified.
        if (!verified)
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Tài khoản chưa được xác thực. Vui lòng xác thực email trước khi đăng nhập.");
        UserResponse profile = reconcileVerification(loadProfile(c), c);
        // Cache the name we were just handed, so that refresh() -- and with it every rotated access
        // token -- can be signed from this database alone. A profile with no name must not erase a
        // name we already hold.
        String name = profile.getFullName();
        if (name == null || name.isBlank()) {
            name = c.getFullName();
        } else {
            credentials.fullName(c.getUserId(), name);
        }
        return tokens(c, name, profile, request.isRememberMe());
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
            String role = PUBLIC_REGISTRATION_ROLE;

            String fullName = claims.name() != null && !claims.name().isBlank()
                    ? claims.name()
                    : email.split("@")[0];

            UUID userId = UUID.randomUUID();
            credential = new Credential(
                    userId,
                    email,
                    passwords.encode(UUID.randomUUID().toString()),
                    role,
                    true,
                    true,
                    fullName
            );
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
                                            email,
                                            role,
                                            fullName,
                                            "",
                                            true))));
        } else {
            if (!credential.isActive()) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Tài khoản đã bị khóa. Vui lòng liên hệ quản trị viên.");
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
    public TokenService.RefreshResult refresh(String raw) {
        String hash = hash(raw);
        RefreshSession session = sessions.validSession(hash, raw).orElse(null);
        if (session == null) {
            if (credentials.lockedForRefreshToken(hash, raw))
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Tài khoản đã bị khóa");
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid refresh token");
        }
        UUID userId = session.getUserId();
        // Read before revokeToken below: rotation marks this row revoked, and it is the only place the
        // browser's answer to the "remember me" box is written down. Re-issuing the wrong kind of
        // cookie here would silently undo that answer at the first access-token expiry.
        boolean remembered = session.isRemembered();
        Credential c =
                credentials
                        .byId(userId)
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.UNAUTHORIZED, "Invalid refresh token"));
        if (!c.isActive())
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Tài khoản đã bị khóa");
        if (!c.isVerified())
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid refresh token");
        sessions.revokeToken(hash, raw);
        // No call to user-service here, on purpose. The browser discards the `user` field of this
        // response, and the fullName claim now comes from auth_db, so this method -- the hot path
        // every 401 funnels into -- no longer depends on user-service being up. That is what
        // removes H8 structurally rather than by tuning the retry numbers.
        return new TokenService.RefreshResult(tokens(c, c.getFullName(), null, remembered), remembered);
    }

    @Transactional
    public void logout(UUID userId, String refreshToken) {
        if (userId != null) sessions.revokeUser(userId);
        // The access token may already have expired, which is exactly the moment someone comes back to
        // log out -- and with only the header to go on, that call used to revoke nothing while still
        // answering 200. The refresh cookie names the session on its own, so revoke that too. Both
        // updates are idempotent, and a caller presenting neither gets a harmless no-op.
        if (refreshToken != null && !refreshToken.isBlank())
            sessions.revokeToken(hash(refreshToken), refreshToken);
    }

    /**
     * Not {@code @Transactional}: {@link #requireOtp} is a remote call, and holding a pooled
     * connection -- and this account's row lock -- across it is the same defect as H8. Only the two
     * writes that must land together are wrapped.
     */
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
        transactions.executeWithoutResult(
                status -> {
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
                                            new UserVerificationChangedEvent(
                                                    c.getUserId(), true))));
                });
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

    /** Same shape as {@link #verifyOtp}, and for the same reason. */
    public void resetPassword(ResetPasswordRequest request) {
        requireOtp(PASSWORD_RESET_OTP_TYPE, request.getEmail(), request.getOtp(), true);
        Credential c =
                credentials
                        .byEmail(request.getEmail())
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.BAD_REQUEST, OTP_REJECTED));
        // bcrypt is tens of milliseconds of CPU. Hashing inside the transaction would hold a pooled
        // connection for the whole of it -- the very thing this change is about.
        String hash = passwords.encode(request.getNewPassword());
        transactions.executeWithoutResult(
                status -> {
                    credentials.password(c.getUserId(), hash);
                    sessions.revokeUser(c.getUserId());
                });
    }

    /**
     * Changes the password of a signed-in user who still knows the current one; anyone who does not
     * (a Google-created account never chose one) goes through {@link #forgotPassword} instead.
     *
     * <p>A wrong current password is a 400, never a 401: the web client reads every 401 as an expired
     * access token, refreshes and replays, so the user would never see why the change failed. Every
     * other session is ended -- that is the point of changing a password someone else may know -- but
     * the one making the change keeps working when its refresh token is presented. Same transaction
     * shape as {@link #resetPassword}, for the same reason.
     */
    public void changePassword(UUID userId, ChangePasswordRequest request, String currentRefreshToken) {
        Credential c =
                credentials
                        .byId(userId)
                        .filter(Credential::isActive)
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.FORBIDDEN, "Tài khoản đã bị vô hiệu hóa"));
        if (!passwords.matches(request.getCurrentPassword(), c.getPasswordHash()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Mật khẩu hiện tại không đúng");
        String hash = passwords.encode(request.getNewPassword());
        boolean keepCurrent = currentRefreshToken != null && !currentRefreshToken.isBlank();
        transactions.executeWithoutResult(
                status -> {
                    credentials.password(userId, hash);
                    if (keepCurrent)
                        sessions.revokeUserExcept(
                                userId, hash(currentRefreshToken), currentRefreshToken);
                    else sessions.revokeUser(userId);
                });
    }

    /** Roles an admin may grant. Registration still only offers ORGANIZER and ATTENDEE. */
    public static final java.util.Set<String> GRANTABLE_ROLES = java.util.Set.of("ORGANIZER", "VENDOR");

    /**
     * Promotes an ATTENDEE to ORGANIZER or VENDOR. Every session of that user is revoked: the role
     * is a claim inside the access token, so the user has to sign in again to receive it.
     * user-service learns the new role from the UserRoleChanged event.
     *
     * @return the role now stored
     */
    public String grantRole(UUID userId, String requestedRole) {
        String role = requestedRole == null ? "" : requestedRole.trim().toUpperCase(java.util.Locale.ROOT);
        if (!GRANTABLE_ROLES.contains(role))
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Vai trò chỉ được là ORGANIZER hoặc VENDOR");
        Credential c =
                credentials
                        .byId(userId)
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.NOT_FOUND, "Không tìm thấy người dùng"));
        if (!"ATTENDEE".equals(c.getRole()))
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Chỉ tài khoản người tham dự mới được nâng cấp vai trò");
        transactions.executeWithoutResult(
                status -> {
                    // Re-checked in the UPDATE itself: two admins clicking at once promote once.
                    if (credentials.promoteAttendee(userId, role) != 1)
                        throw new ResponseStatusException(
                                HttpStatus.CONFLICT,
                                "Chỉ tài khoản người tham dự mới được nâng cấp vai trò");
                    sessions.revokeUser(userId);
                    UUID id = UUID.randomUUID();
                    outbox.append(
                            id,
                            "UserRoleChanged",
                            userId,
                            toJson(
                                    envelope(
                                            id,
                                            "UserRoleChanged",
                                            userId,
                                            new UserRoleChangedEvent(userId, role, c.getFullName()))));
                });
        return role;
    }

    @Transactional
    public String changeStatus(UUID adminId, UUID userId, String status) {
        if (!"ACTIVE".equals(status) && !"LOCKED".equals(status))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Trạng thái chỉ được là ACTIVE hoặc LOCKED");
        Credential c = credentials.byId(userId).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy người dùng"));
        if (userId.equals(adminId))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Không thể tự khóa tài khoản của mình");
        if ("ADMIN".equals(c.getRole()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Không thể khóa tài khoản quản trị viên");
        credentials.setActive(userId, "ACTIVE".equals(status));
        if ("LOCKED".equals(status)) sessions.revokeUser(userId);
        UUID id = UUID.randomUUID();
        outbox.append(id, "UserStatusChanged", userId,
                toJson(envelope(id, "UserStatusChanged", userId, new UserStatusChangedEvent(userId, status))));
        return status;
    }

    public String revokeRole(UUID userId) {
        Credential c = credentials.byId(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Không tìm thấy người dùng"));
        transactions.executeWithoutResult(status -> {
            if (credentials.demoteToAttendee(userId) != 1)
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Chỉ tài khoản ORGANIZER hoặc VENDOR mới có thể từ bỏ vai trò");
            sessions.revokeUser(userId);
            UUID id = UUID.randomUUID();
            outbox.append(id, "UserRoleChanged", userId,
                    toJson(envelope(id, "UserRoleChanged", userId,
                            new UserRoleChangedEvent(userId, "ATTENDEE", c.getFullName()))));
        });
        return "ATTENDEE";
    }

    /**
     * Mints a refresh token, stores only its hash, and returns the raw value.
     *
     * <p>Split out of {@link #tokens} when the profile read left it: minting a session is a pure
     * database write, and having a remote call share the helper is what dragged REST inside
     * {@code refresh()}'s transaction in the first place.
     */
    private String issueRefreshToken(Credential c, boolean remembered) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String refresh = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        sessions.create(
                UUID.randomUUID(),
                c.getUserId(),
                hash(refresh),
                Instant.now().plusSeconds(refreshSeconds),
                remembered);
        return refresh;
    }

    private AuthResponse tokensWithFallback(Credential c, String fallbackFullName) {
        // Google sign-in carries no "remember me" answer -- GoogleAuthRequest has no such field -- so the
        // session is minted non-remembered. Change this only together with a field on the request.
        String refresh = issueRefreshToken(c, false);
        UserResponse profile;
        try {
            profile = loadProfile(c);
        } catch (Exception e) {
            profile = UserResponse.builder()
                    .id(c.getUserId())
                    .email(c.getEmail())
                    .fullName(fallbackFullName != null && !fallbackFullName.isBlank() ? fallbackFullName : c.getEmail().split("@")[0])
                    .role(c.getRole())
                    .isVerified(c.isVerified())
                    .build();
        }
        // Corrects the flag in place rather than copying field by field, which dropped every field the
        // copy did not list.
        profile = reconcileVerification(profile, c);
        String name = profile.getFullName();
        if (name == null || name.isBlank()) {
            name = c.getFullName() != null && !c.getFullName().isBlank() ? c.getFullName() : fallbackFullName;
        } else {
            try {
                credentials.fullName(c.getUserId(), name);
            } catch (Exception ignored) {
            }
        }
        return new AuthResponse(jwt.accessToken(c, name), refresh, profile);
    }

    /**
     * @param fullName the name to sign into the token -- the profile's, the cached one, or null
     * @param profile the profile to hand back to the client, or null when the client discards it
     *     (which is the case for refresh, and why refresh needs no network)
     * @param remembered carried onto the new session row so the next rotation re-issues the same kind
     *     of cookie, rather than only the login that started the chain getting it right
     */
    private AuthResponse tokens(
            Credential c, String fullName, UserResponse profile, boolean remembered) {
        String refresh = issueRefreshToken(c, remembered);
        return new AuthResponse(jwt.accessToken(c, fullName), refresh, profile);
    }

    /**
     * Reads the profile, waiting out the one race that is real: user-service builds its row from the
     * {@code UserRegistered} event, so immediately after a registration -- or an ADMIN bootstrap --
     * the id genuinely does not exist yet.
     *
     * <p>The budget is {@code profile-wait-ms} in total, not per attempt, and every attempt is
     * bounded by the client's own connect and read timeouts. Failures are classified rather than
     * retried blindly: a missing profile or a refused connection is that race and is worth waiting
     * out; a timeout, a 5xx or an undecodable body is an incident, and retrying it would only make
     * the caller endure the outage for longer.
     *
     * <p>Never called from inside a transaction.
     */
    private UserResponse loadProfile(Credential credential) {
        long deadline = System.nanoTime() + Duration.ofMillis(profileWaitMs).toNanos();
        while (true) {
            try {
                UserResponse profile =
                        users.get()
                                .uri("/internal/users/{id}", credential.getUserId())
                                .retrieve()
                                .body(UserResponse.class);
                if (profile != null) return profile;
            } catch (HttpClientErrorException.NotFound notCreatedYet) {
                // Fall through to the wait: this is the UserRegistered race.
            } catch (ResourceAccessException unreachable) {
                // A refused connection means user-service is still coming up, and waiting is exactly
                // right. Any other I/O failure -- notably a socket timeout, which is what both a read
                // timeout and a connect timeout surface as -- means the path to it is broken and no
                // amount of waiting will help.
                if (!causedByRefusedConnection(unreachable)) throw profileUnavailable(unreachable);
            } catch (RestClientException broken) {
                throw profileUnavailable(broken);
            }
            if (System.nanoTime() >= deadline) break;
            try {
                Thread.sleep(profileRetryIntervalMs);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw profileUnavailable(null);
    }

    private static ResponseStatusException profileUnavailable(Throwable cause) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, PROFILE_UNAVAILABLE, cause);
    }

    /**
     * Whether the connection was actively refused, as opposed to merely slow. The cause chain is
     * walked rather than inspected one level deep, because how deeply the client factory nests the
     * original {@link ConnectException} is its business, not ours.
     */
    private static boolean causedByRefusedConnection(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConnectException) return true;
        }
        return false;
    }

    /**
     * user-service learns that an account was verified one Kafka hop after we do, so its copy of the
     * flag can still read false on the very first login after the code is confirmed. The client
     * should see what we just verified, not what the other service has caught up to.
     */
    private static UserResponse reconcileVerification(UserResponse profile, Credential c) {
        if (!Boolean.valueOf(c.isVerified()).equals(profile.getIsVerified()))
            profile.setIsVerified(c.isVerified());
        // The credential decides the role (it is what the token carries); user-service only catches
        // up once it has consumed UserRoleChanged.
        if (c.getRole() != null && !c.getRole().equals(profile.getRole())) profile.setRole(c.getRole());
        return profile;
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
