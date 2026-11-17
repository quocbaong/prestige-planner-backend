package com.prestigeplanner.auth.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.auth.service.ServiceTokenService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.Map;
import java.util.Set;

@RestController
public class ServiceTokenController {
    private static final Set<String> FIELDS = Set.of("grant_type", "client_id", "client_secret", "audience", "scope");
    private final ServiceTokenService service;
    private final ObjectMapper mapper;

    public ServiceTokenController(ServiceTokenService service, ObjectMapper mapper) {
        this.service = service;
        this.mapper = mapper;
    }

    @PostMapping(path = "/api/v1/internal/service-tokens", consumes = "application/json")
    public ResponseEntity<Map<String, Object>> issue(@RequestBody byte[] body) {
        if (body.length > 1048576) throw invalid();
        JsonNode json;
        try { json = mapper.readTree(body); } catch (IOException e) { throw invalid(); }
        if (json == null || !json.isObject()) throw invalid();
        var names = json.fieldNames();
        while (names.hasNext()) if (!FIELDS.contains(names.next())) throw invalid();
        for (String field : Set.of("grant_type", "client_id", "client_secret", "audience")) {
            if (!valid(json.get(field))) throw invalid();
        }
        if (!"client_credentials".equals(json.get("grant_type").textValue()) ||
                (json.has("scope") && !valid(json.get("scope")))) throw invalid();
        String token = service.issue(json.get("client_id").textValue(), json.get("client_secret").textValue(),
                json.get("audience").textValue(), json.has("scope") ? json.get("scope").textValue() : null);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Map.of("access_token", token, "token_type", "Bearer", "expires_in", service.ttl()));
    }

    private static boolean valid(JsonNode value) { return value != null && value.isTextual() && !value.textValue().isEmpty(); }
    private static ResponseStatusException invalid() { return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid request"); }
}
