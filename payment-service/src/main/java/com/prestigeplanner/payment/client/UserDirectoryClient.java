package com.prestigeplanner.payment.client;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.UUID;

@Component
public class UserDirectoryClient {
    private final RestClient users;

    public UserDirectoryClient(
            RestClient.Builder builder,
            @Value("${prestigeplanner.payment.user-service-url:http://localhost:8082}") String userServiceUrl) {
        this.users = builder.baseUrl(userServiceUrl).build();
    }

    public String email(UUID userId) {
        UserSnapshot snapshot = users.get()
                .uri("/internal/users/{id}", userId)
                .retrieve()
                .body(UserSnapshot.class);
        if (snapshot == null || snapshot.email() == null || snapshot.email().isBlank()) {
            throw new IllegalStateException("User Service returned no email for organizer " + userId);
        }
        return snapshot.email();
    }

    private record UserSnapshot(String email) {}
}
