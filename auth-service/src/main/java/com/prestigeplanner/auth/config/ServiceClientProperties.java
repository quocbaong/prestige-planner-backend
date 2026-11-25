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
    private final Client order;
    private final Client event;
    private final long ttl;

    @org.springframework.beans.factory.annotation.Autowired
    public ServiceClientProperties(
            @Value("${prestigeplanner.auth.service-token-seconds:300}") long ttl,
            @Value("${prestigeplanner.auth.service-clients.ai-secret:}") String aiSecret,
            @Value("${prestigeplanner.auth.service-clients.chat-secret:}") String chatSecret,
            @Value("${prestigeplanner.auth.service-clients.ai-audiences:chat-service,event-service,order-service,ticket-service,auth-service}") String aiAudiences,
            @Value("${prestigeplanner.auth.service-clients.chat-audiences:ai-service,auth-service}") String chatAudiences,
            @Value("${prestigeplanner.auth.service-clients.ai-scopes:ai:context:read,event:access-decision,chat:content-invalidate,order:ai-read,ticket:ai-read,event:ai-read,auth:ai-grant:issue,order:ai-ownership,ticket:ai-ownership}") String aiScopes,
            @Value("${prestigeplanner.auth.service-clients.chat-scopes:auth:account-check,ai:content-access:check,auth:ai-authorization:register,auth:ai-authorization:revoke,auth:ai-authorization:introspect}") String chatScopes,
            @Value("${prestigeplanner.auth.service-clients.ticket-secret:}") String ticketSecret,
            @Value("${prestigeplanner.auth.service-clients.ticket-audiences:chat-service,auth-service}") String ticketAudiences,
            @Value("${prestigeplanner.auth.service-clients.ticket-scopes:chat:realtime:publish,auth:ai-authorization:introspect}") String ticketScopes,
            @Value("${prestigeplanner.auth.service-clients.order-secret:}") String orderSecret,
            @Value("${prestigeplanner.auth.service-clients.order-audiences:auth-service}") String orderAudiences,
            @Value("${prestigeplanner.auth.service-clients.order-scopes:auth:ai-authorization:introspect}") String orderScopes,
            @Value("${prestigeplanner.auth.service-clients.event-secret:}") String eventSecret,
            @Value("${prestigeplanner.auth.service-clients.event-audiences:auth-service}") String eventAudiences,
            @Value("${prestigeplanner.auth.service-clients.event-scopes:auth:ai-authorization:introspect}") String eventScopes) {
        if (ttl < 1) throw new IllegalArgumentException("Service token TTL must be positive");
        this.ttl = ttl;
        this.ai = new Client(aiSecret, values(aiAudiences), values(aiScopes));
        this.chat = new Client(chatSecret, values(chatAudiences), values(chatScopes));
        this.ticket = new Client(ticketSecret, values(ticketAudiences), values(ticketScopes));
        this.order = new Client(orderSecret, values(orderAudiences), values(orderScopes));
        this.event = new Client(eventSecret, values(eventAudiences), values(eventScopes));
    }

    public ServiceClientProperties(long ttl, String aiSecret, String chatSecret, String aiAudiences, String chatAudiences,
            String aiScopes, String chatScopes, String ticketSecret, String ticketAudiences, String ticketScopes) {
        this(ttl, aiSecret, chatSecret, aiAudiences, chatAudiences, aiScopes, chatScopes, ticketSecret, ticketAudiences, ticketScopes,
                "", "auth-service", "auth:ai-authorization:introspect", "", "auth-service", "auth:ai-authorization:introspect");
    }

    private static Set<String> values(String input) {
        return Arrays.stream(input.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    public Client client(String id) {
        return switch (id) { case "ai-service" -> ai; case "chat-service" -> chat; case "ticket-service" -> ticket; case "order-service" -> order; case "event-service" -> event; default -> null; };
    }

    public long ttl() { return ttl; }
}
