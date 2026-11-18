package com.prestigeplanner.auth.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.prestigeplanner.auth.service.AccountAccessCheckService;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

@RestController
public class AccountAccessCheckController {
    private final AccountAccessCheckService service;
    public AccountAccessCheckController(AccountAccessCheckService service) { this.service = service; }

    @PostMapping("/api/v1/internal/account-access-checks")
    public AccountAccessCheckService.Result check(@AuthenticationPrincipal Jwt jwt, @RequestBody JsonNode body) {
        if (jwt == null || jwt.getExpiresAt() == null || !jwt.getExpiresAt().isAfter(Instant.now())
                || !"service".equals(jwt.getClaimAsString("typ"))
                || !List.of("auth-service").equals(jwt.getAudience())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        String scope = jwt.getClaimAsString("scope");
        if (!"chat-service".equals(jwt.getSubject()) || scope == null
                || !Arrays.asList(scope.split("\\s+")).contains("auth:account-check")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        if (!body.isObject() || body.size() != 1 || !body.hasNonNull("userId") || !body.get("userId").isTextual()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        try {
            return service.check(UUID.fromString(body.get("userId").textValue()));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
    }
}
