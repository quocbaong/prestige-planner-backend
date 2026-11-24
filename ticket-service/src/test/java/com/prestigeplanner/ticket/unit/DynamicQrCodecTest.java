package com.prestigeplanner.ticket.unit;

import com.prestigeplanner.ticket.qr.DynamicQrCodec;
import com.prestigeplanner.ticket.qr.DynamicQrCodec.Failure;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DynamicQrCodecTest {
    private static final String SECRET = "test-only-qr-secret-at-least-32-characters";
    private static final UUID ID = UUID.fromString("12345678-1234-5678-9abc-123456789abc");
    private DynamicQrCodec codec(long second) {
        return new DynamicQrCodec(SECRET, 60, 10, Clock.fixed(Instant.ofEpochSecond(second), ZoneOffset.UTC));
    }
    private String flip(String token) {
        byte[] data = Base64.getUrlDecoder().decode(token.substring(5));
        data[data.length - 1] ^= 1;
        return token.substring(0, 5) + Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }
    @Test void qrBoundariesAndSignatures() {
        String current = codec(120).issue(ID, 1).payload();
        String previous = codec(60).issue(ID, 1).payload();
        String older = codec(0).issue(ID, 1).payload();
        String future = codec(180).issue(ID, 1).payload();
        assertThat(codec(129).verify(current, id -> Optional.of(1)).ticketId()).isEqualTo(ID);
        assertThat(codec(129).verify(previous, id -> Optional.of(1)).ticketId()).isEqualTo(ID);
        assertThat(codec(130).verify(previous, id -> Optional.of(1)).failure()).isEqualTo(Failure.EXPIRED);
        assertThat(codec(129).verify(older, id -> Optional.of(1)).failure()).isEqualTo(Failure.EXPIRED);
        assertThat(codec(129).verify(future, id -> Optional.of(1)).failure()).isEqualTo(Failure.EXPIRED);
        assertThat(codec(129).verify(flip(current), id -> Optional.of(1)).failure()).isEqualTo(Failure.BAD_SIGNATURE);
        assertThat(codec(129).verify(current, id -> Optional.of(2)).failure()).isEqualTo(Failure.BAD_SIGNATURE);
        assertThat(codec(129).issue(ID, 1).ttlSeconds()).isEqualTo(51);
        assertThat(codec(129).issue(ID, 1).expiresAt()).isEqualTo(Instant.ofEpochSecond(180));
    }
    @Test void linksAndSecretExposure() {
        String link = codec(120).issueLink(ID, 1);
        assertThat(codec(120).verifyLink(link, id -> Optional.of(1)).ticketId()).isEqualTo(ID);
        assertThat(codec(120).verifyLink(flip(link), id -> Optional.of(1)).failure()).isEqualTo(Failure.BAD_SIGNATURE);
        assertThat(codec(120).verifyLink(link, id -> Optional.of(2)).failure()).isEqualTo(Failure.BAD_SIGNATURE);
        assertThat(link).doesNotContain(SECRET);
        assertThat(codec(120).issue(ID, 1).payload()).doesNotContain(SECRET);
        assertThat(DynamicQrCodec.class.getMethods()).noneMatch(m -> m.getName().toLowerCase().contains("key") || m.getName().toLowerCase().contains("secret"));
    }
    @Test void invalidConfigurationFailsContextWithoutDisclosure() {
        for (String value : new String[] {"", "short-secret"}) {
            new ApplicationContextRunner().withUserConfiguration(DynamicQrCodec.class)
                    .withPropertyValues("prestigeplanner.ticket.qr.secret=" + value, "prestigeplanner.ticket.qr.step-seconds=60", "prestigeplanner.ticket.qr.grace-seconds=10")
                    .run(context -> {
                        assertThat(context).hasFailed();
                        assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalArgumentException.class);
                        assertThat(context.getStartupFailure()).hasRootCauseMessage("prestigeplanner.ticket.qr.secret must contain at least 32 characters");
                    });
        }
        assertThatThrownBy(() -> new DynamicQrCodec(SECRET, 0, 0, Clock.systemUTC())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DynamicQrCodec(SECRET, 10, 10, Clock.systemUTC())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DynamicQrCodec(SECRET, 10, -1, Clock.systemUTC())).isInstanceOf(IllegalArgumentException.class);
    }
}
