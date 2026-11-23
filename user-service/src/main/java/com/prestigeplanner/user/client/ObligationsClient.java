package com.prestigeplanner.user.client;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class ObligationsClient {
    private final RestClient client;
    private final String eventUrl, eventToken, paymentUrl, paymentToken, marketplaceUrl, marketplaceToken;
    @org.springframework.beans.factory.annotation.Autowired
    public ObligationsClient(@Value("${prestigeplanner.user.obligations.event-url}") String eventUrl,
            @Value("${prestigeplanner.user.obligations.event-token}") String eventToken,
            @Value("${prestigeplanner.user.obligations.payment-url}") String paymentUrl,
            @Value("${prestigeplanner.user.obligations.payment-token}") String paymentToken,
            @Value("${prestigeplanner.user.obligations.marketplace-url}") String marketplaceUrl,
            @Value("${prestigeplanner.user.obligations.marketplace-token}") String marketplaceToken) {
        this(eventUrl, eventToken, paymentUrl, paymentToken, marketplaceUrl, marketplaceToken, timedBuilder());
    }
    public ObligationsClient(String eventUrl, String eventToken, String paymentUrl, String paymentToken, String marketplaceUrl, String marketplaceToken, RestClient.Builder builder) {
        this.client = builder.build();
        this.eventUrl=eventUrl; this.eventToken=eventToken; this.paymentUrl=paymentUrl; this.paymentToken=paymentToken;
        this.marketplaceUrl=marketplaceUrl; this.marketplaceToken=marketplaceToken;
    }
    private static RestClient.Builder timedBuilder() {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(Duration.ofSeconds(10));
        return RestClient.builder().requestFactory(factory);
    }
    public record Result(boolean clear, List<JsonNode> blockers) {}
    public Result check(UUID user, String role) {
        List<JsonNode> blockers = new ArrayList<>();
        if ("ORGANIZER".equals(role)) {
            collect(blockers, eventUrl + "/api/v1/internal/events/obligations?organizerId=" + user, eventToken, "event-service");
            collect(blockers, paymentUrl + "/api/v1/internal/finance/obligations?organizerId=" + user, paymentToken, "payment-service");
        } else if ("VENDOR".equals(role)) {
            collect(blockers, paymentUrl + "/api/v1/internal/finance/obligations?userId=" + user + "&role=VENDOR", paymentToken, "payment-service");
        }
        collect(blockers, marketplaceUrl + "/api/v1/internal/marketplace/obligations?userId=" + user + "&role=" + role, marketplaceToken, "marketplace-service");
        return new Result(blockers.isEmpty(), List.copyOf(blockers));
    }
    private void collect(List<JsonNode> blockers, String uri, String token, String source) {
        try {
            JsonNode body = client.get().uri(uri).header("X-Service-Token", token).retrieve()
                    .onStatus(status -> !status.is2xxSuccessful(), (request, response) -> { throw new IllegalStateException("Obligations service refused request"); })
                    .body(JsonNode.class);
            if (body == null || !body.path("clear").isBoolean() || !body.path("blockers").isArray()
                    || (!body.path("clear").asBoolean() && body.path("blockers").isEmpty())
                    || (body.path("clear").asBoolean() && !body.path("blockers").isEmpty())) throw new IllegalStateException("Invalid obligations response");
            body.path("blockers").forEach(blockers::add);
        } catch (RuntimeException ex) {
            var blocker = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
            blocker.put("source", source); blocker.put("code", "UNREACHABLE"); blocker.put("message", "Không kiểm tra được " + source);
            blockers.add(blocker);
        }
    }
}
