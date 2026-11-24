package com.prestigeplanner.auth.unit;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.prestigeplanner.auth.config.SecurityConfig;
import com.prestigeplanner.auth.controller.AuthenticationController;
import com.prestigeplanner.auth.controller.TokenController;
import com.prestigeplanner.auth.dto.request.GoogleAuthRequest;
import com.prestigeplanner.auth.dto.request.LoginRequest;
import com.prestigeplanner.auth.dto.response.AuthResponse;
import com.prestigeplanner.auth.service.AuthenticationService;
import com.prestigeplanner.auth.service.JwtKeyService;
import com.prestigeplanner.auth.service.TokenService;
import com.prestigeplanner.auth.web.RefreshCookieFactory;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

/**
 * What the browser is allowed to hold after M6.
 *
 * <p>The contract is deliberately asymmetric: a web client names no platform and gets the refresh
 * token in a cookie it cannot script against, while a client that announces itself (the Expo APK,
 * which has no cookie jar) still gets it in the body. Either way exactly one carrier holds it.
 *
 * <p>Cookie assertions read the raw {@code Set-Cookie} header rather than MockMvc's parsed
 * {@code Cookie}, because the attributes <em>are</em> the contract here -- a parsed cookie that
 * quietly dropped {@code HttpOnly} or {@code Path} would be the exact regression worth catching.
 */
@WebMvcTest(controllers = {AuthenticationController.class, TokenController.class})
@Import({SecurityConfig.class, RefreshCookieFactory.class})
class AuthCookieFlowTest {
    private static final String COOKIE = RefreshCookieFactory.NAME;
    private static final String CREDENTIALS =
            "{\"email\":\"user@example.test\",\"password\":\"password123\"}";
    private static final String CREDENTIALS_REMEMBERED =
            "{\"email\":\"user@example.test\",\"password\":\"password123\",\"rememberMe\":true}";

    @Autowired MockMvc mvc;
    @MockBean AuthenticationService authentication;
    @MockBean TokenService tokens;
    @MockBean JwtKeyService keys;
    @MockBean JwtDecoder jwtDecoder;

    private static AuthResponse issued(String access, String refresh) {
        return new AuthResponse(access, refresh, null);
    }

    @Test
    void loginKeepsTheRefreshTokenOutOfTheBodyAndInAnHttpOnlyCookie() throws Exception {
        when(authentication.login(any(LoginRequest.class)))
                .thenReturn(issued("access-1", "refresh-1"));

        mvc.perform(post("/api/v1/auth/login").contentType(APPLICATION_JSON).content(CREDENTIALS))
                .andExpect(status().isOk())
                .andExpect(
                        header().string(
                                        HttpHeaders.SET_COOKIE,
                                        allOf(
                                                containsString("refresh_token=refresh-1"),
                                                containsString("HttpOnly"),
                                                containsString("Path=/api/v1/auth"),
                                                containsString("SameSite=Strict"))))
                .andExpect(jsonPath("$.accessToken").value("access-1"))
                // The change is void if the JSON still carries a 7-day credential an XSS can read --
                // moving the access token to memory and the refresh token to a cookie is exactly this
                // assertion, so it is the point of the test rather than a detail of it.
                .andExpect(jsonPath("$.refreshToken").doesNotExist());
    }

    @Test
    void aClientThatAnnouncesItselfAsMobileGetsTheTokenInTheBodyInstead() throws Exception {
        when(authentication.login(any(LoginRequest.class)))
                .thenReturn(issued("access-1", "refresh-1"));

        mvc.perform(post("/api/v1/auth/login")
                        .contentType(APPLICATION_JSON)
                        .header(AuthenticationController.CLIENT_PLATFORM_HEADER, "mobile")
                        .content(CREDENTIALS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refreshToken").value("refresh-1"))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
    }

    @Test
    void refreshReadsTheTokenFromTheCookieAndRotatesItInPlace() throws Exception {
        when(tokens.refresh("cookie-token"))
                .thenReturn(new TokenService.RefreshResult(issued("access-2", "refresh-2"), true));

        // A body that names no token, which is the shape the browser actually sends: the cookie alone
        // has to be enough.
        mvc.perform(post("/api/v1/auth/refresh")
                        .contentType(APPLICATION_JSON)
                        .content("{}")
                        .cookie(new Cookie(COOKIE, "cookie-token")))
                .andExpect(status().isOk())
                .andExpect(
                        header().string(
                                        HttpHeaders.SET_COOKIE,
                                        allOf(
                                                containsString("refresh_token=refresh-2"),
                                                containsString("HttpOnly"),
                                                containsString("Path=/api/v1/auth"))))
                .andExpect(jsonPath("$.accessToken").value("access-2"))
                .andExpect(jsonPath("$.refreshToken").doesNotExist());
    }

    @Test
    void refreshStillAcceptsATokenInTheBodyForAClientWithNoCookieJar() throws Exception {
        when(tokens.refresh("body-token"))
                .thenReturn(new TokenService.RefreshResult(issued("access-2", "refresh-2"), false));

        mvc.perform(post("/api/v1/auth/refresh")
                        .contentType(APPLICATION_JSON)
                        .content("{\"refreshToken\":\"body-token\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refreshToken").value("refresh-2"))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
    }

    @Test
    void refreshWithNeitherCookieNorBodyIsRejectedWithoutTouchingTheSessionStore() throws Exception {
        // An empty JSON object rather than no body at all, so the assertion does not hinge on how
        // Spring resolves a missing optional body.
        mvc.perform(post("/api/v1/auth/refresh").contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());

        verify(tokens, never()).refresh(any());
    }

    @Test
    void logoutRevokesTheSessionTheCookieNamesEvenWithNoUsableAccessToken() throws Exception {
        mvc.perform(post("/api/v1/auth/logout").cookie(new Cookie(COOKIE, "cookie-token")))
                .andExpect(status().isOk())
                .andExpect(
                        header().string(
                                        HttpHeaders.SET_COOKIE,
                                        allOf(
                                                containsString("refresh_token="),
                                                containsString("Max-Age=0"),
                                                containsString("Path=/api/v1/auth"))));

        // No Authorization header at all. An expired access token used to make logout a no-op that
        // still answered 200, leaving the session alive for the rest of its seven days. This is the
        // only logout shape the web client produces -- it deliberately sends no bearer, because both
        // the gateway and the resource-server filter reject a stale one before the cookie is read.
        verify(authentication).logout(null, "cookie-token");
    }

    @Test
    void aBearerThatVerifiesEndsEverySessionForThatAccount() throws Exception {
        UUID userId = UUID.randomUUID();
        // A decodable token, because the resource-server filter runs before the controller and a
        // bearer it cannot decode never reaches it. The web client never sends one here; this is the
        // path a non-browser client takes, where the access token names the account rather than the
        // single session the cookie names.
        when(jwtDecoder.decode("good"))
                .thenReturn(Jwt.withTokenValue("good")
                        .header("alg", "none")
                        .subject(userId.toString())
                        .build());
        when(keys.verifiedUserId("good")).thenReturn(userId);

        mvc.perform(post("/api/v1/auth/logout").header("Authorization", "Bearer good"))
                .andExpect(status().isOk());

        verify(authentication).logout(userId, null);
    }

    @Test
    void googleLoginOnTheWebGetsTheSameHttpOnlyCookieAndNoTokenInTheBody() throws Exception {
        when(authentication.googleLogin(any(GoogleAuthRequest.class)))
                .thenReturn(issued("access-g", "refresh-g"));

        mvc.perform(post("/api/v1/auth/google")
                        .contentType(APPLICATION_JSON)
                        .content("{\"idToken\":\"id-token\"}"))
                .andExpect(status().isOk())
                .andExpect(
                        header().string(
                                        HttpHeaders.SET_COOKIE,
                                        allOf(
                                                containsString("refresh_token=refresh-g"),
                                                containsString("HttpOnly"),
                                                containsString("Path=/api/v1/auth"),
                                                not(containsString("Max-Age")))))
                .andExpect(jsonPath("$.accessToken").value("access-g"))
                .andExpect(jsonPath("$.refreshToken").doesNotExist());
    }

    @Test
    void googleLoginThatAsksToBeRememberedGetsTheSevenDayCookie() throws Exception {
        when(authentication.googleLogin(any(GoogleAuthRequest.class)))
                .thenReturn(issued("access-g", "refresh-g"));

        mvc.perform(post("/api/v1/auth/google")
                        .contentType(APPLICATION_JSON)
                        .content("{\"idToken\":\"id-token\",\"rememberMe\":true}"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=604800")));
    }

    @Test
    void googleLoginFromMobileKeepsTheTokenInTheBody() throws Exception {
        when(authentication.googleLogin(any(GoogleAuthRequest.class)))
                .thenReturn(issued("access-g", "refresh-g"));

        mvc.perform(post("/api/v1/auth/google")
                        .contentType(APPLICATION_JSON)
                        .header(AuthenticationController.CLIENT_PLATFORM_HEADER, "mobile")
                        .content("{\"idToken\":\"id-token\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refreshToken").value("refresh-g"))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
    }

    @Test
    void loginWithoutAskingToBeRememberedGetsASessionCookie() throws Exception {
        when(authentication.login(any(LoginRequest.class)))
                .thenReturn(issued("access-1", "refresh-1"));

        mvc.perform(post("/api/v1/auth/login").contentType(APPLICATION_JSON).content(CREDENTIALS))
                .andExpect(status().isOk())
                .andExpect(
                        header().string(
                                        HttpHeaders.SET_COOKIE,
                                        allOf(
                                                containsString("refresh_token=refresh-1"),
                                                containsString("HttpOnly"),
                                                // No Max-Age is the feature, not an omission: the browser
                                                // drops this cookie when it closes, so a shared machine
                                                // does not stay signed in for the full seven days.
                                                not(containsString("Max-Age")))));
    }

    @Test
    void loginThatAsksToBeRememberedGetsTheSevenDayCookie() throws Exception {
        when(authentication.login(any(LoginRequest.class)))
                .thenReturn(issued("access-1", "refresh-1"));

        mvc.perform(post("/api/v1/auth/login")
                        .contentType(APPLICATION_JSON)
                        .content(CREDENTIALS_REMEMBERED))
                .andExpect(status().isOk())
                .andExpect(
                        header().string(
                                        HttpHeaders.SET_COOKIE,
                                        containsString("Max-Age=604800")));
    }

    @Test
    void refreshKeepsASessionCookieSessionScopedInsteadOfPromotingIt() throws Exception {
        when(tokens.refresh("cookie-token"))
                .thenReturn(new TokenService.RefreshResult(issued("access-2", "refresh-2"), false));

        // Rotation re-issues the cookie from the session row, which is the only place the checkbox's
        // answer survives. If that answer were dropped here, a single-visit login would quietly become
        // a seven-day one the first time an access token expired.
        mvc.perform(post("/api/v1/auth/refresh")
                        .contentType(APPLICATION_JSON)
                        .content("{}")
                        .cookie(new Cookie(COOKIE, "cookie-token")))
                .andExpect(status().isOk())
                .andExpect(
                        header().string(
                                        HttpHeaders.SET_COOKIE,
                                        allOf(
                                                containsString("refresh_token=refresh-2"),
                                                containsString("HttpOnly"),
                                                not(containsString("Max-Age")))));
    }
}
