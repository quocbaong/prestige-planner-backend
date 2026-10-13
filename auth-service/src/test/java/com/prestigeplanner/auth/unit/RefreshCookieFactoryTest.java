package com.prestigeplanner.auth.unit;

import static org.assertj.core.api.Assertions.assertThat;

import com.prestigeplanner.auth.web.RefreshCookieFactory;

import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseCookie;

import java.time.Duration;

/**
 * The refresh cookie is the one thing in M6 that replaces a 7-day credential sitting in
 * localStorage, so each of its attributes is load-bearing and asserted individually.
 *
 * <p>The two shapes at the bottom are what a numberless "remember me" means: remembered gets a
 * cookie with a Max-Age, which outlives the browser; not remembered gets a session cookie, which the
 * browser drops when it closes. Asserting the rendered header text alongside the parsed attribute is
 * deliberate -- Spring answers a negative duration for an unset Max-Age, but "no Max-Age in the
 * header" is the contract the browser actually acts on.
 */
class RefreshCookieFactoryTest {
    private static final long SEVEN_DAYS = 604800;

    private static RefreshCookieFactory factory(boolean secure) {
        return new RefreshCookieFactory(secure, "Strict", "/api/v1/auth", SEVEN_DAYS);
    }

    @Test
    void issuesAScriptUnreadableCookieScopedToTheAuthEndpoints() {
        ResponseCookie cookie = factory(false).issue("raw-token", true);

        assertThat(cookie.getName()).isEqualTo("refresh_token");
        assertThat(cookie.getValue()).isEqualTo("raw-token");
        // The whole point: an XSS can no longer read the credential the way it reads localStorage.
        assertThat(cookie.isHttpOnly()).isTrue();
        // Narrow on purpose -- every other API call must not drag the long-lived token along.
        assertThat(cookie.getPath()).isEqualTo("/api/v1/auth");
        // Strict is what stands in for a CSRF token, and it is only sound while the app and the
        // gateway share a registrable domain.
        assertThat(cookie.getSameSite()).isEqualTo("Strict");
        assertThat(cookie.getMaxAge()).isEqualTo(Duration.ofSeconds(SEVEN_DAYS));
    }

    @Test
    void marksTheCookieSecureOnlyWhenTheDeploymentSaysSo() {
        // Local development runs over plain http, where a Secure cookie is simply never stored.
        assertThat(factory(false).issue("raw-token", true).isSecure()).isFalse();
        assertThat(factory(true).issue("raw-token", true).isSecure()).isTrue();
    }

    @Test
    void clearExpiresTheCookieInPlaceRatherThanDroppingItsAttributes() {
        ResponseCookie cookie = factory(false).clear();

        assertThat(cookie.getValue()).isEmpty();
        assertThat(cookie.getMaxAge()).isZero();
        // Path and HttpOnly have to match the issued cookie, or the browser keeps the original.
        assertThat(cookie.getPath()).isEqualTo("/api/v1/auth");
        assertThat(cookie.isHttpOnly()).isTrue();
    }

    @Test
    void aLoginThatDidNotAskToBeRememberedGetsASessionCookie() {
        ResponseCookie cookie = factory(false).issue("raw-token", false);

        // Still HttpOnly and still narrowly scoped: not being remembered weakens how long the token
        // lives, never who can read it. Both would be regressions if they drifted.
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getPath()).isEqualTo("/api/v1/auth");
        assertThat(cookie.getSameSite()).isEqualTo("Strict");
        // No Max-Age and no Expires -- the browser drops it on close. That single difference is the
        // entire feature; everything else about the cookie has to stay identical.
        //
        // Spring does not answer null here: an unset Max-Age comes back as a negative duration
        // (-1S). The rendered header is therefore the honest assertion, since it is what the browser
        // reads, and the negative duration is only the same fact stated in Spring's own vocabulary.
        assertThat(cookie.getMaxAge()).isNegative();
        assertThat(cookie.toString()).doesNotContain("Max-Age");
    }

    @Test
    void aLoginThatAskedToBeRememberedGetsTheSevenDayCookie() {
        ResponseCookie cookie = factory(false).issue("raw-token", true);

        assertThat(cookie.getMaxAge()).isEqualTo(Duration.ofSeconds(SEVEN_DAYS));
        assertThat(cookie.toString()).contains("Max-Age=" + SEVEN_DAYS);
    }
}
