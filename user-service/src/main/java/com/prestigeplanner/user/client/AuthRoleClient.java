package com.prestigeplanner.user.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

@Component
public class AuthRoleClient {
    private final RestClient client;
    private final ObjectMapper json;

    @org.springframework.beans.factory.annotation.Autowired
    public AuthRoleClient(@Value("${prestigeplanner.user.auth-service-url}") String baseUrl, ObjectMapper json) {
        this(baseUrl, json, timedBuilder());
    }
    public AuthRoleClient(String baseUrl, ObjectMapper json, RestClient.Builder builder) {
        this.client = builder.baseUrl(baseUrl).build();
        this.json = json;
    }
    private static RestClient.Builder timedBuilder() {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(Duration.ofSeconds(10));
        return RestClient.builder().requestFactory(factory);
    }

    public void grant(UUID userId, String role, String authorization) {
        try {
            client.patch().uri("/api/v1/admin/users/{userId}/role", userId)
                    .header("Authorization", authorization).body(Map.of("role", role)).retrieve()
                    .onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                        String message;
                        try { message = json.readTree(response.getBody()).path("message").asText(); }
                        catch (java.io.IOException ex) { message = ""; }
                        if (message.isBlank()) message = response.getStatusText();
                        throw new ResponseStatusException(response.getStatusCode(), message);
                    }).toBodilessEntity();
        } catch (RestClientResponseException ex) {
            String message;
            try { message = json.readTree(ex.getResponseBodyAsByteArray()).path("message").asText(); }
            catch (java.io.IOException ignored) { message = ""; }
            if (message.isBlank()) message = ex.getStatusText();
            throw new ResponseStatusException(ex.getStatusCode(), message, ex);
        } catch (ResourceAccessException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Không kết nối được dịch vụ xác thực", ex);
        }
    }
    public void revoke(UUID userId, String authorization) {
        try {
            client.post().uri("/api/v1/admin/users/{userId}/role/revoke", userId)
                    .header("Authorization", authorization).retrieve()
                    .onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                        String message;
                        try { message = json.readTree(response.getBody()).path("message").asText(); }
                        catch (java.io.IOException ex) { message = ""; }
                        if (message.isBlank()) message = response.getStatusText();
                        throw new ResponseStatusException(response.getStatusCode(), message);
                    }).toBodilessEntity();
        } catch (RestClientResponseException ex) {
            String message;
            try { message = json.readTree(ex.getResponseBodyAsByteArray()).path("message").asText(); }
            catch (java.io.IOException ignored) { message = ""; }
            if (message.isBlank()) message = ex.getStatusText();
            throw new ResponseStatusException(ex.getStatusCode(), message, ex);
        } catch (ResourceAccessException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Không kết nối được dịch vụ xác thực", ex);
        }
    }
}
