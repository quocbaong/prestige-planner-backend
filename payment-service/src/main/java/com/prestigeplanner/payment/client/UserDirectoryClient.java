package com.prestigeplanner.payment.client;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.UUID;

@Component
public class UserDirectoryClient {
    private final RestClient users;

    public UserDirectoryClient(
            RestClient.Builder builder,
            @Value("${prestigeplanner.payment.user-service-url:http://localhost:8082}") String userServiceUrl,
            @Value("${prestigeplanner.clients.connect-timeout-ms:1000}") long connectTimeoutMs,
            @Value("${prestigeplanner.clients.read-timeout-ms:2000}") long readTimeoutMs) {
        this.users = builder.baseUrl(userServiceUrl)
                .requestFactory(withTimeouts(connectTimeoutMs, readTimeoutMs))
                .build();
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

    /**
     * A bare {@code RestClient} has no timeout at all, so a user-service that accepted the connection
     * and then hung blocked the calling thread for as long as it cared to. {@code
     * SimpleClientHttpRequestFactory} ships with spring-web, so this needs no new dependency.
     */
    private static ClientHttpRequestFactory withTimeouts(long connectTimeoutMs, long readTimeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(connectTimeoutMs));
        factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        return factory;
    }

    private record UserSnapshot(String email) {}
}
