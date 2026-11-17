package com.prestigeplanner.auth.service;

import com.prestigeplanner.auth.config.ServiceClientProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

@Service
public class ServiceTokenService {
    private final ServiceClientProperties clients;
    private final JwtKeyService keys;

    public ServiceTokenService(ServiceClientProperties clients, JwtKeyService keys) {
        this.clients = clients;
        this.keys = keys;
    }

    public String issue(String clientId, String secret, String audience, String scope) {
        var client = clients.client(clientId);
        if (client == null || client.secret().isBlank() || !MessageDigest.isEqual(
                client.secret().getBytes(StandardCharsets.UTF_8), secret.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid client credentials");
        }
        if (!client.audiences().contains(audience) || (scope != null &&
                Arrays.stream(scope.split(" ", -1)).anyMatch(s -> !client.scopes().contains(s)))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Service access denied");
        }
        return keys.serviceToken(clientId, audience, scope, clients.ttl());
    }

    public long ttl() { return clients.ttl(); }
}
