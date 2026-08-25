package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.config.PaymentIdentity;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentIdentityTest {
    @Test
    void usesVerifiedJwtIdentityBeforeForwardedHeader() {
        UUID jwtId = UUID.randomUUID();
        Jwt jwt = Jwt.withTokenValue("token").header("alg", "none")
                .subject(jwtId.toString()).issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build();
        var authentication = new UsernamePasswordAuthenticationToken(jwt, "token");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-User-Id", UUID.randomUUID().toString());
        request.addHeader(PaymentIdentity.VERIFIED_HEADER, "true");

        assertThat(PaymentIdentity.user(authentication, request)).isEqualTo(jwtId);
    }

    @Test
    void rejectsUnverifiedForwardedIdentity() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-User-Id", UUID.randomUUID().toString());

        assertThatThrownBy(() -> PaymentIdentity.user(null, request))
                .isInstanceOf(AccessDeniedException.class);
    }
}
