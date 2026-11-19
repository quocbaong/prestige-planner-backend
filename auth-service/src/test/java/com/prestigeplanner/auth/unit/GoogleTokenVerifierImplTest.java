package com.prestigeplanner.auth.unit;

import com.prestigeplanner.auth.dto.response.GoogleUserClaims;
import com.prestigeplanner.auth.service.impl.GoogleTokenVerifierImpl;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GoogleTokenVerifierImplTest {
    private static final String MOCK_TOKEN = "mock-google:victim@example.com:X";

    @Test
    void rejectsMockTokenWhenDisabled() {
        var verifier = new GoogleTokenVerifierImpl("", false, new MockEnvironment());
        assertThatThrownBy(() -> verifier.verify(MOCK_TOKEN))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
                    assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
                    assertThat(ex.getReason()).isEqualTo("Invalid Google token");
                });
    }

    @Test
    void acceptsMockTokenWhenEnabled() {
        var verifier = new GoogleTokenVerifierImpl("", true, new MockEnvironment());
        GoogleUserClaims claims = verifier.verify(MOCK_TOKEN);
        assertThat(claims.email()).isEqualTo("victim@example.com");
        assertThat(claims.emailVerified()).isTrue();
    }

    @Test
    void rejectsMissingTokens() {
        var verifier = new GoogleTokenVerifierImpl("", false, new MockEnvironment());
        for (String token : new String[] {null, "", "  "}) {
            assertThatThrownBy(() -> verifier.verify(token))
                    .isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
                        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
                        assertThat(ex.getReason()).isEqualTo("Google token is required");
                    });
        }
    }

    @Test
    void refusesMockTokensInProdEvenWithAnotherProfile() {
        var environment = new MockEnvironment();
        environment.setActiveProfiles("docker", "prod");
        assertThatThrownBy(() -> new GoogleTokenVerifierImpl("", true, environment))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void permitsProdWhenMockTokensAreDisabled() {
        var environment = new MockEnvironment();
        environment.setActiveProfiles("prod");
        assertThatCode(() -> new GoogleTokenVerifierImpl("", false, environment)).doesNotThrowAnyException();
    }
}
