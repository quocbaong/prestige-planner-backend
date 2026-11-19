package com.prestigeplanner.auth.service.impl;

import com.nimbusds.jwt.SignedJWT;
import com.prestigeplanner.auth.dto.response.GoogleUserClaims;
import com.prestigeplanner.auth.service.GoogleTokenVerifier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.util.Date;
import java.util.Map;

@Component
@Slf4j
public class GoogleTokenVerifierImpl implements GoogleTokenVerifier {
    private final RestClient restClient;
    private final String expectedAudience;
    private final boolean allowMockTokens;

    public GoogleTokenVerifierImpl(String expectedAudience) {
        this(expectedAudience, false, new StandardEnvironment());
    }

    @Autowired
    public GoogleTokenVerifierImpl(
            @Value("${prestigeplanner.auth.google-client-id:}") String expectedAudience,
            @Value("${prestigeplanner.auth.google.allow-mock-tokens:false}") boolean allowMockTokens,
            Environment environment) {
        if (allowMockTokens && environment.acceptsProfiles(Profiles.of("prod"))) {
            throw new IllegalStateException("Mock Google tokens cannot be enabled in prod");
        }
        this.allowMockTokens = allowMockTokens;
        this.restClient = RestClient.builder().baseUrl("https://oauth2.googleapis.com").build();
        this.expectedAudience = expectedAudience != null ? expectedAudience.trim() : "";
    }

    @Override
    public GoogleUserClaims verify(String token) {
        if (token == null || token.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Google token is required");
        }

        if (token.startsWith("mock-google:")) {
            if (!allowMockTokens) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid Google token");
            }
            return parseMockToken(token);
        }

        if (token.startsWith("ey") && token.indexOf('.') > 0) {
            try {
                return verifyIdToken(token);
            } catch (ResponseStatusException rse) {
                throw rse;
            } catch (Exception e) {
                log.warn("Failed to parse as JWT ID token ({}), attempting access token verification", e.getMessage());
            }
        }

        return verifyAccessToken(token);
    }

    private GoogleUserClaims verifyIdToken(String idToken) {
        try {
            // Pre-validate JWT structure & expiry using Nimbus
            SignedJWT signedJWT = SignedJWT.parse(idToken);
            Date expirationTime = signedJWT.getJWTClaimsSet().getExpirationTime();
            if (expirationTime != null && expirationTime.before(new Date())) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Google ID token has expired");
            }

            // Verify with Google tokeninfo endpoint
            Map<String, Object> tokenInfo = restClient.get()
                    .uri(uriBuilder -> uriBuilder.path("/tokeninfo").queryParam("id_token", idToken).build())
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {});

            if (tokenInfo == null || tokenInfo.containsKey("error")) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid Google ID token");
            }

            String iss = (String) tokenInfo.get("iss");
            if (iss == null || (!iss.equals("accounts.google.com") && !iss.equals("https://accounts.google.com"))) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid Google token issuer");
            }

            if (!expectedAudience.isEmpty()) {
                String aud = (String) tokenInfo.get("aud");
                if (!expectedAudience.equals(aud)) {
                    throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Google ID token audience does not match configured client ID");
                }
            }

            Object emailVerifiedObj = tokenInfo.get("email_verified");
            boolean emailVerified = Boolean.TRUE.equals(emailVerifiedObj) || "true".equalsIgnoreCase(String.valueOf(emailVerifiedObj));
            if (!emailVerified) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Google email is not verified");
            }

            String email = (String) tokenInfo.get("email");
            String name = (String) tokenInfo.get("name");
            String picture = (String) tokenInfo.get("picture");
            String sub = (String) tokenInfo.get("sub");

            return new GoogleUserClaims(email, name, picture, sub, true);
        } catch (ResponseStatusException rse) {
            throw rse;
        } catch (Exception e) {
            log.error("Failed to verify Google ID token with Google tokeninfo: {}", e.getMessage());
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Failed to verify Google ID token: " + e.getMessage(), e);
        }
    }

    private GoogleUserClaims verifyAccessToken(String accessToken) {
        try {
            Map<String, Object> tokenInfo = restClient.get()
                    .uri(uriBuilder -> uriBuilder.path("/tokeninfo").queryParam("access_token", accessToken).build())
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {});

            if (tokenInfo == null || tokenInfo.containsKey("error")) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid Google access token");
            }

            if (!expectedAudience.isEmpty()) {
                String aud = (String) tokenInfo.get("aud");
                String azp = (String) tokenInfo.get("azp");
                if (!expectedAudience.equals(aud) && !expectedAudience.equals(azp)) {
                    throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Google token audience does not match configured client ID");
                }
            }

            Object emailVerifiedObj = tokenInfo.get("email_verified");
            boolean emailVerified = Boolean.TRUE.equals(emailVerifiedObj) || "true".equalsIgnoreCase(String.valueOf(emailVerifiedObj));
            if (!emailVerified) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Google email is not verified");
            }

            String email = (String) tokenInfo.get("email");
            String sub = (String) tokenInfo.get("sub");
            String name = email != null ? email.split("@")[0] : "Google User";
            String picture = "";

            try {
                RestClient userinfoClient = RestClient.builder().baseUrl("https://www.googleapis.com").build();
                Map<String, Object> userInfo = userinfoClient.get()
                        .uri("/oauth2/v3/userinfo")
                        .header("Authorization", "Bearer " + accessToken)
                        .retrieve()
                        .body(new ParameterizedTypeReference<Map<String, Object>>() {});
                if (userInfo != null) {
                    if (userInfo.get("name") instanceof String n && !n.isBlank()) {
                        name = n;
                    }
                    if (userInfo.get("picture") instanceof String p) {
                        picture = p;
                    }
                }
            } catch (Exception ex) {
                log.debug("Could not fetch userinfo profile: {}", ex.getMessage());
            }

            return new GoogleUserClaims(email, name, picture, sub, true);
        } catch (ResponseStatusException rse) {
            throw rse;
        } catch (Exception e) {
            log.error("Failed to verify Google access token: {}", e.getMessage());
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Failed to verify Google access token: " + e.getMessage(), e);
        }
    }

    private GoogleUserClaims parseMockToken(String mockToken) {
        String[] parts = mockToken.split(":");
        String email = parts.length > 1 && !parts[1].isBlank() ? parts[1].trim() : "google.user@example.com";
        String name = parts.length > 2 && !parts[2].isBlank() ? parts[2].trim() : "Google User";
        String sub = "mock-google-sub-" + email.hashCode();
        return new GoogleUserClaims(email, name, "https://lh3.googleusercontent.com/mock", sub, true);
    }
}
