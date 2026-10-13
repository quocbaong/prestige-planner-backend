package com.prestigeplanner.auth.web;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Builds the two {@code Set-Cookie} headers that carry the refresh token.
 *
 * <p>Before M6 the refresh token sat in a localStorage entry, where any script on the page could read
 * it and hold the account for the full seven days the token lives. {@code HttpOnly} removes that
 * reader entirely, and the narrow {@code Path} keeps the long-lived token off every other API call.
 *
 * <p>{@code SameSite=Strict} is what stands in for a CSRF token here, and it is only sufficient while
 * the app and the gateway share a registrable domain -- which they do under the single-domain
 * deployment this is built for. Putting the frontend on its own registrable domain would need
 * {@code SameSite=None; Secure} <em>and</em> a CSRF token; the settings below are exposed so that
 * stays a configuration decision rather than a code change, but the CSRF token is not written.
 */
@Component
public class RefreshCookieFactory {
    public static final String NAME = "refresh_token";

    private final boolean secure;
    private final String sameSite;
    private final String path;
    private final Duration maxAge;

    public RefreshCookieFactory(
            @Value("${prestigeplanner.auth.cookie.secure:false}") boolean secure,
            @Value("${prestigeplanner.auth.cookie.same-site:Strict}") String sameSite,
            @Value("${prestigeplanner.auth.cookie.path:/api/v1/auth}") String path,
            @Value("${prestigeplanner.auth.refresh-token-seconds}") long refreshSeconds) {
        this.secure = secure;
        this.sameSite = sameSite;
        this.path = path;
        this.maxAge = Duration.ofSeconds(refreshSeconds);
    }

    /**
     * @param persistent whether the browser should keep this cookie past the current browsing session.
     *     The login page's "remember me" box is the only thing that decides it, and the decision is
     *     replayed on every rotation rather than only at login -- see {@code
     *     refresh_sessions.is_remembered}.
     */
    public ResponseCookie issue(String token, boolean persistent) {
        ResponseCookie.ResponseCookieBuilder cookie = base(token);
        // Leaving Max-Age off is not the same as setting it to zero: the first is a session cookie the
        // browser drops when it closes, the second deletes one immediately. Omitting the attribute is
        // the entire feature, so it must not be "simplified" into a zero.
        return persistent ? cookie.maxAge(maxAge).build() : cookie.build();
    }

    /**
     * The same attributes with {@code Max-Age=0}. They have to match the issued cookie exactly: a
     * differing Path would make the browser treat this as a different cookie and keep the original.
     */
    public ResponseCookie clear() {
        return base("").maxAge(Duration.ZERO).build();
    }

    private ResponseCookie.ResponseCookieBuilder base(String value) {
        return ResponseCookie.from(NAME, value)
                .httpOnly(true)
                .secure(secure)
                .sameSite(sameSite)
                .path(path);
    }
}
