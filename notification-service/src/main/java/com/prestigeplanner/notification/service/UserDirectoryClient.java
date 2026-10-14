package com.prestigeplanner.notification.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.*;

@Slf4j
@Component
public class UserDirectoryClient {
    private final RestClient client;
    public UserDirectoryClient(RestClient.Builder builder, @Value("${prestigeplanner.notification.user-service-url:http://localhost:8082}") String baseUrl) {
        this.client = builder.baseUrl(baseUrl).build();
    }
    public List<Recipient> recipients(String target) {
        try {
            Recipient[] result = client.get().uri(uri -> uri.path("/internal/notification-recipients").queryParam("target", target == null ? "all" : target).build()).retrieve().body(Recipient[].class);
            return result == null ? List.of() : List.of(result);
        } catch (Exception ex) {
            log.warn("notification recipient snapshot unavailable target={}: {}", target, ex.getMessage());
            throw new UserDirectoryUnavailableException(target, ex);
        }
    }
    public Optional<Recipient> findById(UUID id) {
        if (id == null) return Optional.empty();
        try {
            Recipient result = client.get()
                    .uri("/internal/users/{id}", id)
                    .retrieve()
                    .body(Recipient.class);
            return Optional.ofNullable(result);
        } catch (Exception ex) {
            log.warn("user directory lookup failed for id={}: {}", id, ex.getMessage());
            return Optional.empty();
        }
    }

    public record Recipient(UUID id, String email, String fullName, String role) {}
}
