package com.prestigeplanner.auth.controller;

import com.prestigeplanner.auth.dto.request.LoginRequest;
import com.prestigeplanner.auth.dto.response.AuthResponse;
import com.prestigeplanner.auth.service.*;
import com.prestigeplanner.auth.web.RefreshCookieFactory;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequiredArgsConstructor
public class AuthenticationController {
    /**
     * How a client with no cookie jar announces itself. Only a caller that sets this receives the
     * refresh token in the response body; everyone else gets it in an HttpOnly cookie, which is the
     * whole point of M6 -- script can no longer read a credential that lives for seven days.
     */
    public static final String CLIENT_PLATFORM_HEADER = "X-Client-Platform";

    private static final String MOBILE = "mobile";

    private final AuthenticationService authentication;
    private final JwtKeyService keys;
    private final RefreshCookieFactory cookies;

    @PostMapping("/api/v1/auth/login")
    ResponseEntity<AuthResponse> login(
            @Valid @RequestBody LoginRequest request,
            @RequestHeader(value = CLIENT_PLATFORM_HEADER, required = false) String platform) {
        AuthResponse issued = authentication.login(request);
        // Exactly one carrier, never both. Shipping the token in the body as well would hand it back
        // to whatever script is running at the moment of login, and the cookie would buy nothing.
        // The flag is read off the request, not the response: it is the browser's answer to the login
        // page's checkbox, and it only means anything for the response that carries a cookie. A mobile
        // client keeps its token in the body, so the flag is simply unused on that branch.
        return isMobile(platform)
                ? ResponseEntity.ok(issued)
                : ResponseEntity.ok()
                        .header(
                                HttpHeaders.SET_COOKIE,
                                cookies.issue(issued.getRefreshToken(), request.isRememberMe())
                                        .toString())
                        .body(withoutRefreshToken(issued));
    }

    @PostMapping("/api/v1/auth/google")
    ResponseEntity<AuthResponse> googleLogin(
            @Valid @RequestBody com.prestigeplanner.auth.dto.request.GoogleAuthRequest request,
            @RequestHeader(value = CLIENT_PLATFORM_HEADER, required = false) String platform) {
        AuthResponse issued = authentication.googleLogin(request);
        // Same single carrier as password login. Returning the refresh token in the body here left
        // the web with no cookie at all, so every reload's boot refresh answered 401 and signed a
        // Google user out.
        return isMobile(platform)
                ? ResponseEntity.ok(issued)
                : ResponseEntity.ok()
                        .header(
                                HttpHeaders.SET_COOKIE,
                                cookies.issue(issued.getRefreshToken(), request.isRememberMe())
                                        .toString())
                        .body(withoutRefreshToken(issued));
    }

    @PostMapping("/api/v1/auth/logout")
    ResponseEntity<String> logout(
            @RequestHeader(value = "Authorization", required = false) String header,
            @CookieValue(value = RefreshCookieFactory.NAME, required = false) String cookieToken) {
        // verifiedUserId answers null rather than throwing for a token that is expired, forged or
        // absent, which is what lets a logout after the access token lapsed fall through to the
        // cookie instead of quietly revoking nothing.
        UUID id =
                header != null && header.startsWith("Bearer ")
                        ? keys.verifiedUserId(header.substring(7))
                        : null;
        authentication.logout(id, cookieToken);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookies.clear().toString())
                .body("Logged out successfully");
    }

    @GetMapping("/.well-known/jwks.json")
    Map<String, Object> jwks() {
        return keys.jwks();
    }

    private static boolean isMobile(String platform) {
        return platform != null && MOBILE.equalsIgnoreCase(platform.trim());
    }

    /** Everything the web client may keep, minus the credential the cookie now holds. */
    private static AuthResponse withoutRefreshToken(AuthResponse issued) {
        return new AuthResponse(issued.getAccessToken(), null, issued.getUser());
    }
}
