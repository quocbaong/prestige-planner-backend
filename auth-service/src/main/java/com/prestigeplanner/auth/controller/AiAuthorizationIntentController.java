package com.prestigeplanner.auth.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.prestigeplanner.auth.service.AiAuthorizationIntentService;
import com.prestigeplanner.auth.service.JwtKeyService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/internal/ai-authorizations")
public class AiAuthorizationIntentController {
    private final AiAuthorizationIntentService service;
    private final JwtKeyService keys;
    public AiAuthorizationIntentController(AiAuthorizationIntentService service, JwtKeyService keys) { this.service=service; this.keys=keys; }
    private void authorize(Jwt jwt, Set<String> clients, String scope) {
        if (jwt == null || jwt.getExpiresAt() == null || !jwt.getExpiresAt().isAfter(Instant.now()) || !"service".equals(jwt.getClaimAsString("typ")) || !List.of("auth-service").equals(jwt.getAudience()))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        String scopes=jwt.getClaimAsString("scope");
        if (!clients.contains(jwt.getSubject()) || scopes==null || !Arrays.asList(scopes.split("\\s+")).contains(scope)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }
    private void fields(JsonNode body, Set<String> names) {
        if (body == null || !body.isObject() || body.size()!=names.size()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        for (String name:names) if (!body.hasNonNull(name)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    }
    private String string(JsonNode body, String name) {
        if (!body.get(name).isTextual()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return body.get(name).textValue();
    }
    @PostMapping
    public AiAuthorizationIntentService.Registration register(@AuthenticationPrincipal Jwt jwt, @RequestHeader(value="X-User-Token",required=false) String token, @RequestBody JsonNode body) {
        authorize(jwt,Set.of("chat-service"),"auth:ai-authorization:register");
        UUID user=token == null ? null : keys.verifiedUserId(token);
        if (user==null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        fields(body,Set.of("runId","feature","resourceConstraints","deadlineAt"));
        try { return service.register(user,jwt.getSubject(),string(body,"runId"),string(body,"feature"),body.get("resourceConstraints"),Instant.parse(string(body,"deadlineAt"))); }
        catch (java.time.DateTimeException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST); }
    }
    @PostMapping("/{id}/grants")
    public org.springframework.http.ResponseEntity<AiAuthorizationIntentService.Grant> grant(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestBody JsonNode body) {
        authorize(jwt, Set.of("ai-service"), "auth:ai-grant:issue");
        fields(body, Set.of("runId", "audience", "scopes"));
        if (!body.get("scopes").isArray()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var scopes = new java.util.ArrayList<String>();
        for (JsonNode scope : body.get("scopes")) {
            if (!scope.isTextual()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            scopes.add(scope.textValue());
        }
        return org.springframework.http.ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(service.grant(id, string(body,"runId"), string(body,"audience"), scopes, keys));
    }
    @PostMapping("/{id}/revoke")
    public AiAuthorizationIntentService.Decision revoke(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestHeader(value="Idempotency-Key",required=false) String key, @RequestBody JsonNode body) {
        authorize(jwt,Set.of("chat-service"),"auth:ai-authorization:revoke");
        fields(body,Set.of("reason")); return service.revoke(id,jwt.getSubject(),key,string(body,"reason"));
    }
    @PostMapping("/introspect")
    public AiAuthorizationIntentService.Decision introspect(@AuthenticationPrincipal Jwt jwt, @RequestBody JsonNode body) {
        authorize(jwt,Set.of("chat-service","order-service","ticket-service","event-service"),"auth:ai-authorization:introspect");
        fields(body,Set.of("authorizationRef"));
        try { return service.introspect(UUID.fromString(string(body,"authorizationRef"))); }
        catch (IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST); }
    }
}
