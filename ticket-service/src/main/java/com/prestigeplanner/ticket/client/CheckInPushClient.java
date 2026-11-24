package com.prestigeplanner.ticket.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.ticket.dto.response.CheckInResultResponse;
import com.prestigeplanner.ticket.entity.Ticket;
import com.prestigeplanner.ticket.repository.TicketRepository;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "prestigeplanner.ticket.persistence-enabled", havingValue = "true")
public class CheckInPushClient {
    private static final Logger log = LoggerFactory.getLogger(CheckInPushClient.class);
    private final TicketRepository tickets;
    private final ObjectMapper json;
    private final String authUrl, chatUrl, secret;
    private final HttpClient http = HttpClient.newBuilder()
            // HTTP/1.1 on purpose: the default h2c upgrade header makes socket.io in chat-service drop the request.
            .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(2)).build();
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 2, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(100));
    private final AtomicBoolean blankLogged = new AtomicBoolean();
    private String token;
    private Instant refreshAt = Instant.EPOCH;

    public CheckInPushClient(TicketRepository tickets, ObjectMapper json, Environment env) {
        this.tickets = tickets;
        this.json = json;
        this.authUrl = env.getProperty("prestigeplanner.ticket.auth-internal-url", "http://localhost:8081");
        this.chatUrl = env.getProperty("prestigeplanner.ticket.chat-service-url", "http://localhost:8089");
        this.secret = env.getProperty("prestigeplanner.ticket.service-client-secret", "");
    }

    public void afterCheckIn(CheckInResultResponse result, UUID organizerId) {
        try {
            Runnable submit = () -> {
                try { executor.execute(() -> publish(result, organizerId)); }
                catch (RuntimeException e) { warn(result); }
            };
            if (TransactionSynchronizationManager.isSynchronizationActive()
                    && TransactionSynchronizationManager.isActualTransactionActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCommit() { submit.run(); }
                });
            } else submit.run();
        } catch (RuntimeException e) { warn(result); }
    }

    private void publish(CheckInResultResponse result, UUID organizerId) {
        try {
            if (secret == null || secret.isBlank()) {
                if (blankLogged.compareAndSet(false, true)) warn(result);
                return;
            }
            UUID owner = tickets.findById(result.ticketId()).map(Ticket::getOwnerId).orElse(null);
            Map<String, Object> payload = Map.of("ticketId", result.ticketId(), "eventId", result.eventId(),
                    "checkedInAt", result.checkedInAt().toString());
            if (owner != null) sendSafely(owner, "ticket:checked-in", payload, result);
            sendSafely(organizerId, "event:attendee-checked-in", payload, result);
        } catch (Exception e) { warn(result); }
    }

    private void sendSafely(UUID user, String event, Map<String, Object> payload, CheckInResultResponse result) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(chatUrl + "/internal/v1/realtime/users/" + user + "/events"))
                    .timeout(Duration.ofSeconds(2)).header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + token()).POST(HttpRequest.BodyPublishers.ofString(
                            json.writeValueAsString(Map.of("event", event, "payload", payload)))).build();
            if (http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() / 100 != 2)
                throw new IllegalStateException();
        } catch (Exception e) { warn(result); }
    }

    private synchronized String token() throws Exception {
        if (token != null && Instant.now().isBefore(refreshAt)) return token;
        Instant requestedAt = Instant.now();
        HttpRequest request = HttpRequest.newBuilder(URI.create(authUrl + "/api/v1/internal/service-tokens"))
                .timeout(Duration.ofSeconds(2)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of(
                        "grant_type", "client_credentials", "client_id", "ticket-service", "client_secret", secret,
                        "audience", "chat-service", "scope", "chat:realtime:publish")))).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) throw new IllegalStateException();
        JsonNode body = json.readTree(response.body());
        String value = body.path("access_token").asText("");
        long expires = body.path("expires_in").asLong(0);
        if (value.isBlank() || !"Bearer".equals(body.path("token_type").asText()) || expires <= 0) throw new IllegalStateException();
        token = value;
        refreshAt = requestedAt.plusSeconds(Math.max(0, expires - 30));
        return token;
    }

    private void warn(CheckInResultResponse result) {
        log.warn("Check-in push failed ticketId={} eventId={}", result.ticketId(), result.eventId());
    }

    @PreDestroy public void close() { executor.shutdown(); }
}
