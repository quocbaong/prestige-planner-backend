package com.prestigeplanner.gateway.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
public class ServiceHealthController {
    private final RestClient restClient = RestClient.builder().build();

    @Value("${prestigeplanner.upstreams:auth-service,user-service,event-service,ticket-service,order-service,payment-service,marketplace-service,notification-service,chat-service,ai-service,legacy-monolith}")
    private String upstreams;

    @GetMapping("/internal/health/services")
    public Map<String, String> services() {
        Map<String, String> result = new LinkedHashMap<>();
        for (String upstream : upstreams.split(",")) {
            String endpoint = "legacy-monolith".equals(upstream.trim())
                    ? "/api-docs"
                    : "/actuator/health/readiness";
            String url = "http://" + upstream.trim() + ":8080" + endpoint;
            try {
                restClient.get().uri(url).retrieve().toBodilessEntity();
                result.put(upstream.trim(), "UP");
            } catch (Exception ignored) {
                result.put(upstream.trim(), "DOWN");
            }
        }
        return result;
    }
}
