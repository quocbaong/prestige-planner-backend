package com.prestigeplanner.gateway.unit;

import com.prestigeplanner.gateway.ratelimit.RateLimitGlobalFilter;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimitGlobalFilterTest {
    @Test
    void paymentWebhooksAreNotSubjectToThePerIpBudget() {
        RateLimitGlobalFilter filter = filter(1);
        AtomicInteger forwarded = new AtomicInteger();
        GatewayFilterChain chain = exchange -> {
            forwarded.incrementAndGet();
            return Mono.empty();
        };

        for (int i = 0; i < 3; i++) {
            MockServerWebExchange exchange = MockServerWebExchange.from(
                    MockServerHttpRequest.post("/api/v1/payments/webhooks/PAYOS").build());
            filter.filter(exchange, chain).block();
            assertThat(exchange.getResponse().getStatusCode()).isNull();
        }

        assertThat(forwarded).hasValue(3);
    }

    @Test
    void ordinaryRoutesStillUseTheBudget() {
        RateLimitGlobalFilter filter = filter(1);
        AtomicInteger forwarded = new AtomicInteger();
        GatewayFilterChain chain = exchange -> {
            forwarded.incrementAndGet();
            return Mono.empty();
        };

        MockServerWebExchange first = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/organizer/events").build());
        filter.filter(first, chain).block();
        assertThat(first.getResponse().getStatusCode()).isNull();

        MockServerWebExchange second = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/organizer/events").build());
        filter.filter(second, chain).block();
        assertThat(second.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(forwarded).hasValue(1);
    }

    private static RateLimitGlobalFilter filter(int requestsPerMinute) {
        GatewayRouteProperties properties = new GatewayRouteProperties();
        properties.getRateLimit().setEnabled(true);
        properties.getRateLimit().setRequestsPerMinute(requestsPerMinute);
        return new RateLimitGlobalFilter(properties);
    }
}
