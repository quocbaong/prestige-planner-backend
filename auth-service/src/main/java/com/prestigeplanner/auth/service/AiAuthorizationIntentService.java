package com.prestigeplanner.auth.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.prestigeplanner.auth.repository.AiAuthorizationIntentRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

@Service
public class AiAuthorizationIntentService {
    public static final List<String> SCOPES = List.of("order:read", "ticket:read", "event:read", "chat:context:read");
    public record Registration(UUID authorizationRef, Instant expiresAt, List<String> allowedScopes) {}
    public record Decision(boolean active, UUID subjectRef, Integer accessVersion, Instant expiresAt) {}
    private final AiAuthorizationIntentRepository repository;
    private final AccountAccessCheckService access;
    private final ObjectMapper json;
    public AiAuthorizationIntentService(AiAuthorizationIntentRepository repository, AccountAccessCheckService access, ObjectMapper json) {
        this.repository=repository; this.access=access; this.json=json;
    }
    private JsonNode canonical(JsonNode node) {
        if (node.isObject()) {
            ObjectNode result = json.createObjectNode();
            java.util.TreeSet<String> names = new java.util.TreeSet<>(); node.fieldNames().forEachRemaining(names::add);
            names.forEach(name -> result.set(name, canonical(node.get(name)))); return result;
        }
        if (node.isArray()) { var result=json.createArrayNode(); node.forEach(item -> result.add(canonical(item))); return result; }
        return node;
    }
    private String hash(String input) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    @Transactional
    public Registration register(UUID userId, String client, String runId, String feature, JsonNode constraints, Instant deadline) {
        Instant now=Instant.now();
        if (userId == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        if (!"AI_CHAT".equals(feature) || runId == null || runId.isBlank() || runId.length()>64 || constraints == null || !constraints.isArray() || deadline == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        if (!access.check(userId).allowed()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        String normalized=canonical(constraints).toString();
        String requestHash=hash(json.valueToTree(List.of(userId.toString(), client, runId, feature, normalized, deadline.toString())).toString());
        var existing=repository.byRun(runId);
        if (existing.isEmpty()) {
            if (!deadline.isAfter(now)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            Instant expiry=deadline.isBefore(now.plusSeconds(120)) ? deadline : now.plusSeconds(120);
            repository.insert(UUID.randomUUID(), userId, runId, feature, SCOPES, normalized, client, requestHash, expiry);
            existing=repository.byRun(runId);
        }
        var intent=existing.orElseThrow();
        if (!client.equals(intent.client()) || !requestHash.equals(intent.requestHash())) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return new Registration(intent.id(),intent.expiresAt(),SCOPES);
    }
    @Transactional(readOnly=true)
    public Decision introspect(UUID id) {
        return repository.byId(id).map(intent -> new Decision(intent.revokedAt()==null && intent.expiresAt().isAfter(Instant.now())
                && access.check(intent.userId()).allowed(), intent.userId(), intent.accessVersion(), intent.expiresAt()))
                .orElse(new Decision(false,null,null,null));
    }
    public record Grant(String grantToken, Instant expiresAt) {}
    private static final java.util.Map<String, String> AUDIENCE_SCOPE = java.util.Map.of(
            "order-service", "order:read", "ticket-service", "ticket:read",
            "event-service", "event:read", "chat-service", "chat:context:read");

    @Transactional(readOnly=true)
    public Grant grant(UUID id, String runId, String audience, List<String> scopes, JwtKeyService keys) {
        var intent = repository.byId(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
        Instant now = Instant.now();
        String permitted = AUDIENCE_SCOPE.get(audience);
        if (intent.revokedAt() != null || !intent.expiresAt().isAfter(now)
                || !access.check(intent.userId()).allowed() || !java.util.Objects.equals(intent.runId(), runId)
                || permitted == null || scopes == null || scopes.isEmpty()
                || !intent.allowedScopes().containsAll(scopes) || scopes.stream().anyMatch(scope -> !permitted.equals(scope)))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        long ttl = Math.min(60, java.time.Duration.between(now, intent.expiresAt()).getSeconds());
        if (ttl <= 0) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        String token = keys.delegatedGrant(intent.userId(), audience, scopes, runId, id, ttl, intent.expiresAt());
        try {
            return new Grant(token, com.nimbusds.jwt.SignedJWT.parse(token).getJWTClaimsSet().getExpirationTime().toInstant());
        } catch (java.text.ParseException e) { throw new IllegalStateException("Cannot read signed grant expiry", e); }
    }
    @Transactional
    public Decision revoke(UUID id, String client, String key, String reason) {
        if (key == null || key.isBlank() || key.length()>255 || reason == null || reason.isBlank() || reason.length()>1000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        String requestHash=hash(json.valueToTree(List.of(id.toString(),reason)).toString());
        var locked=repository.lockKey(client,key,requestHash,Instant.now().plusSeconds(8*86400L));
        if (!requestHash.equals(locked.hash())) throw new ResponseStatusException(HttpStatus.CONFLICT);
        try {
            if (locked.response()!=null) return json.readValue(locked.response(),Decision.class);
            var intent=repository.lock(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            if (intent.revokedAt()==null) repository.revoke(id,reason,Instant.now());
            var current=repository.byId(id).orElseThrow();
            var result=new Decision(false,current.userId(),current.accessVersion(),current.expiresAt());
            repository.saveResponse(client,key,json.writeValueAsString(result));
            return result;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException("Unable to process revoke response",e); }
    }
}
