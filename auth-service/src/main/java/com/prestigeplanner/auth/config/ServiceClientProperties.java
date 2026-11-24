package com.prestigeplanner.auth.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public class ServiceClientProperties {
    public record Client(String secret, Set<String> audiences, Set<String> scopes) {}
    private final Client ai;
    private final Client chat;
    private final Client ticket;
    private final long ttl;

    public ServiceClientProperties(
            @Value("${prestigeplanner.auth.service-token-seconds:300}") long ttl,
            @Value("${prestigeplanner.auth.service-clients.ai-secret:}") String aiSecret,
            @Value("${prestigeplanner.auth.service-clients.chat-secret:}") String chatSecret,
            @Value("${prestigeplanner.auth.service-clients.ai-audiences:chat-service}") String aiAudiences,
            @Value("${prestigeplanner.auth.service-clients.chat-audiences:ai-service}") String chatAudiences,
            @Value("${prestigeplanner.auth.service-clients.ai-scopes:}") String aiScopes,
            @Value("${prestigeplanner.auth.service-clients.chat-scopes:}") String chatScopes,
            @Value("${prestigeplanner.auth.service-clients.ticket-secret:}") String ticketSecret,
            @Value("${prestigeplanner.auth.service-clients.ticket-audiences:chat-service}") String ticketAudiences,
            @Value("${prestigeplanner.auth.service-clients.ticket-scopes:chat:realtime:publish}") String ticketScopes) {
        if (ttl < 1) throw new IllegalArgumentException("Service token TTL must be positive");
        this.ttl = ttl;
        this.ai = new Client(aiSecret, values(aiAudiences), values(aiScopes));
        this.chat = new Client(chatSecret, values(chatAudiences), values(chatScopes));
        this.ticket = new Client(ticketSecret, values(ticketAudiences), values(ticketScopes));
    }

    private static Set<String> values(String input) {
        return Arrays.stream(input.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    public Client client(String id) {
        return switch (id) { case "ai-service" -> ai; case "chat-service" -> chat; case "ticket-service" -> ticket; default -> null; };
    }

    public long ttl() { return ttl; }
}
