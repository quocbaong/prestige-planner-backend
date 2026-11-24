package com.prestigeplanner.ticket.qr;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public final class DynamicQrCodec {
    private static final byte[] QR_DOMAIN = "PPQ1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] LINK_DOMAIN = "PPL1".getBytes(StandardCharsets.US_ASCII);
    private final byte[] secret;
    private final long stepSeconds;
    private final long graceSeconds;
    private final Clock clock;

    @Autowired
    public DynamicQrCodec(@Value("${prestigeplanner.ticket.qr.secret:}") String secret,
            @Value("${prestigeplanner.ticket.qr.step-seconds}") long stepSeconds,
            @Value("${prestigeplanner.ticket.qr.grace-seconds}") long graceSeconds) {
        this(secret, stepSeconds, graceSeconds, Clock.systemUTC());
    }

    public DynamicQrCodec(String secret, long stepSeconds, long graceSeconds, Clock clock) {
        if (secret == null || secret.isBlank() || secret.length() < 32) {
            throw new IllegalArgumentException("prestigeplanner.ticket.qr.secret must contain at least 32 characters");
        }
        if (stepSeconds <= 0 || graceSeconds < 0 || graceSeconds >= stepSeconds) {
            throw new IllegalArgumentException("QR step-seconds must be positive and grace-seconds must be nonnegative and less than step-seconds");
        }
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.stepSeconds = stepSeconds;
        this.graceSeconds = graceSeconds;
        this.clock = java.util.Objects.requireNonNull(clock);
    }

    public record Issued(String payload, Instant expiresAt, long ttlSeconds) {
        @Override public String toString() { return "Issued[expiresAt=" + expiresAt + ", ttlSeconds=" + ttlSeconds + "]"; }
    }
    public enum Failure { MALFORMED, BAD_SIGNATURE, EXPIRED }
    public record Verification(UUID ticketId, Failure failure) {
        private static Verification success(UUID id) { return new Verification(id, null); }
        private static Verification failed(Failure failure) { return new Verification(null, failure); }
    }

    public Issued issue(UUID ticketId, int tokenVersion) {
        long now = clock.instant().getEpochSecond();
        long step = Math.floorDiv(now, stepSeconds);
        long next = Math.multiplyExact(Math.addExact(step, 1), stepSeconds);
        byte[] body = ByteBuffer.allocate(24).put(uuidBytes(ticketId)).putLong(step).array();
        byte[] signed = ByteBuffer.allocate(16).put(QR_DOMAIN).putLong(step).putInt(tokenVersion).array();
        return new Issued(encode("PPQ1.", body, hmac(ticketKey(ticketId), signed)), Instant.ofEpochSecond(next), Math.max(1, next - now));
    }

    public Verification verify(String payload, Function<UUID, Optional<Integer>> tokenVersionLookup) {
        byte[] data = decode(payload, "PPQ1.", 56);
        if (data == null) return Verification.failed(Failure.MALFORMED);
        ByteBuffer buffer = ByteBuffer.wrap(data);
        UUID id = new UUID(buffer.getLong(), buffer.getLong());
        long step = buffer.getLong();
        byte[] signature = new byte[32];
        buffer.get(signature);
        Optional<Integer> version = tokenVersionLookup.apply(id);
        if (version.isEmpty()) return Verification.failed(Failure.BAD_SIGNATURE);
        byte[] signed = ByteBuffer.allocate(16).put(QR_DOMAIN).putLong(step).putInt(version.get()).array();
        if (!MessageDigest.isEqual(signature, hmac(ticketKey(id), signed))) return Verification.failed(Failure.BAD_SIGNATURE);
        long now = clock.instant().getEpochSecond();
        long current = Math.floorDiv(now, stepSeconds);
        if (step != current && !(current != Long.MIN_VALUE && step == current - 1 && Math.floorMod(now, stepSeconds) < graceSeconds)) {
            return Verification.failed(Failure.EXPIRED);
        }
        return Verification.success(id);
    }

    public String issueLink(UUID ticketId, int tokenVersion) {
        byte[] body = ByteBuffer.allocate(20).put(uuidBytes(ticketId)).putInt(tokenVersion).array();
        byte[] signed = ByteBuffer.allocate(8).put(LINK_DOMAIN).putInt(tokenVersion).array();
        return encode("PPL1.", body, hmac(ticketKey(ticketId), signed));
    }

    public Verification verifyLink(String payload, Function<UUID, Optional<Integer>> tokenVersionLookup) {
        byte[] data = decode(payload, "PPL1.", 52);
        if (data == null) return Verification.failed(Failure.MALFORMED);
        ByteBuffer buffer = ByteBuffer.wrap(data);
        UUID id = new UUID(buffer.getLong(), buffer.getLong());
        int version = buffer.getInt();
        byte[] signature = new byte[32];
        buffer.get(signature);
        byte[] signed = ByteBuffer.allocate(8).put(LINK_DOMAIN).putInt(version).array();
        if (!MessageDigest.isEqual(signature, hmac(ticketKey(id), signed))) return Verification.failed(Failure.BAD_SIGNATURE);
        if (tokenVersionLookup.apply(id).filter(current -> current == version).isEmpty()) return Verification.failed(Failure.BAD_SIGNATURE);
        return Verification.success(id);
    }

    private byte[] ticketKey(UUID id) { return hmac(secret, uuidBytes(id)); }
    private static byte[] uuidBytes(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }
    private static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) { throw new IllegalStateException("HMAC-SHA256 unavailable", e); }
    }
    private static String encode(String prefix, byte[] body, byte[] signature) {
        return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(ByteBuffer.allocate(body.length + signature.length).put(body).put(signature).array());
    }
    private static byte[] decode(String value, String prefix, int length) {
        if (value == null || !value.startsWith(prefix)) return null;
        try {
            String encoded = value.substring(prefix.length());
            byte[] result = Base64.getUrlDecoder().decode(encoded);
            return result.length == length && Base64.getUrlEncoder().withoutPadding().encodeToString(result).equals(encoded) ? result : null;
        } catch (IllegalArgumentException e) { return null; }
    }
}
