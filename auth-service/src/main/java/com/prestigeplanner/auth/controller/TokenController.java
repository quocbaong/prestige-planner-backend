package com.prestigeplanner.auth.controller;

import com.prestigeplanner.auth.dto.request.RefreshTokenRequest;
import com.prestigeplanner.auth.dto.response.AuthResponse;
import com.prestigeplanner.auth.service.TokenService;
import com.prestigeplanner.auth.web.RefreshCookieFactory;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequiredArgsConstructor
public class TokenController {
    private final TokenService tokens;
    private final RefreshCookieFactory cookies;

    /**
     * Two carriers, one endpoint. A browser sends the HttpOnly cookie and is answered with a rotated
     * one; a client with no cookie jar -- the Expo APK -- keeps sending the token in the body and
     * receives its replacement the same way.
     */
    @PostMapping("/api/v1/auth/refresh")
    ResponseEntity<AuthResponse> refresh(
            @CookieValue(value = RefreshCookieFactory.NAME, required = false) String cookieToken,
            @RequestBody(required = false) RefreshTokenRequest body) {
        // The cookie wins when both are present: it is the carrier the browser chose, and its
        // response has to be the rotated cookie rather than a body token.
        boolean viaCookie = cookieToken != null && !cookieToken.isBlank();
        String presented = viaCookie ? cookieToken : body == null ? null : body.getRefreshToken();
        if (presented == null || presented.isBlank())
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid refresh token");

        TokenService.RefreshResult rotated = tokens.refresh(presented);
        // The rotation re-issues the same kind of cookie the session was created with. Rebuilding it
        // as persistent here instead would defeat the checkbox the moment the first access token
        // expired -- which, at fifteen minutes, is a few minutes after login.
        return viaCookie
                ? ResponseEntity.ok()
                        .header(
                                HttpHeaders.SET_COOKIE,
                                cookies.issue(
                                                rotated.tokens().getRefreshToken(),
                                                rotated.remembered())
                                        .toString())
                        .body(withoutRefreshToken(rotated.tokens()))
                : ResponseEntity.ok(rotated.tokens());
    }

    /** Everything the web client may keep, minus the credential the cookie now holds. */
    private static AuthResponse withoutRefreshToken(AuthResponse issued) {
        return new AuthResponse(issued.getAccessToken(), null, issued.getUser());
    }
}
