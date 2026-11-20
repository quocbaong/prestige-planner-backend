package com.prestigeplanner.gateway.unit;

import com.prestigeplanner.gateway.ratelimit.RateLimitGlobalFilter;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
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

    @Test
    void untrustedForwardedAddressesShareRemoteBucket() {
        RateLimitGlobalFilter filter = filter(10);
        assertThat(remaining(filter, "127.0.0.1", "192.0.2.1")).isEqualTo("9");
        assertThat(remaining(filter, "127.0.0.1", "192.0.2.2")).isEqualTo("8");
    }

    @Test
    void trustedForwardedAddressesHaveSeparateBucketsAndMissingHeaderUsesRemote() {
        GatewayRouteProperties properties = new GatewayRouteProperties();
        properties.getRateLimit().setRequestsPerMinute(10);
        properties.getRateLimit().setTrustedProxyHops(1);
        RateLimitGlobalFilter filter = new RateLimitGlobalFilter(properties);
        assertThat(remaining(filter, "127.0.0.1", "192.0.2.1")).isEqualTo("9");
        assertThat(remaining(filter, "127.0.0.1", "192.0.2.2")).isEqualTo("9");
        assertThat(remaining(filter, "127.0.0.1", null)).isEqualTo("9");
        assertThat(remaining(filter, "127.0.0.1", null)).isEqualTo("8");
    }

    @Test
    void expiredWindowsAreEvictedOnAccess() throws Exception {
        class MutableClock extends Clock {
            Instant now = Instant.parse("2026-01-01T00:00:00Z");
            public ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(ZoneId zone) { return this; }
            public Instant instant() { return now; }
        }
        MutableClock clock = new MutableClock();
        RateLimitGlobalFilter filter = new RateLimitGlobalFilter(new GatewayRouteProperties(), clock);
        remaining(filter, "192.0.2.1", null);
        clock.now = clock.now.plusSeconds(60);
        remaining(filter, "192.0.2.2", null);
        var field = RateLimitGlobalFilter.class.getDeclaredField("windows");
        field.setAccessible(true);
        assertThat(((Map<?, ?>) field.get(filter)).keySet()).isEqualTo(java.util.Set.of("192.0.2.2"));
    }

    @Test
    void invalidForwardedAddressesAreForwardedAndCountedInRemoteBucket() {
        GatewayRouteProperties properties = new GatewayRouteProperties();
        properties.getRateLimit().setRequestsPerMinute(10);
        properties.getRateLimit().setTrustedProxyHops(1);
        RateLimitGlobalFilter filter = new RateLimitGlobalFilter(properties);
        AtomicInteger forwarded = new AtomicInteger();
        for (String header : new String[]{"not-an-ip", "nonexistent.invalid"}) {
            var request = MockServerHttpRequest.get("/api/v1/events")
                    .remoteAddress(new InetSocketAddress("127.0.0.1", 1234))
                    .header("X-Forwarded-For", header).build();
            var exchange = MockServerWebExchange.from(request);
            filter.filter(exchange, ignored -> { forwarded.incrementAndGet(); return Mono.empty(); }).block();
            assertThat(exchange.getResponse().getStatusCode()).isNull();
        }
        assertThat(forwarded).hasValue(2);
        assertThat(remaining(filter, "127.0.0.1", null)).isEqualTo("7");
    }

    @Test
    void trustedIpv6LiteralHasItsOwnBucket() {
        GatewayRouteProperties properties = new GatewayRouteProperties();
        properties.getRateLimit().setRequestsPerMinute(10);
        properties.getRateLimit().setTrustedProxyHops(1);
        RateLimitGlobalFilter filter = new RateLimitGlobalFilter(properties);
        assertThat(remaining(filter, "127.0.0.1", "2001:db8::1")).isEqualTo("9");
        assertThat(remaining(filter, "127.0.0.1", null)).isEqualTo("9");
        assertThat(remaining(filter, "127.0.0.1", "2001:db8::1")).isEqualTo("8");
    }

    @Test
    void trustedHopSelectsRightmostEntryAcrossHeaders() {
        GatewayRouteProperties properties = new GatewayRouteProperties();
        properties.getRateLimit().setRequestsPerMinute(10);
        properties.getRateLimit().setTrustedProxyHops(1);
        RateLimitGlobalFilter filter = new RateLimitGlobalFilter(properties);
        assertThat(remaining(filter, "127.0.0.1", "203.0.113.9, 198.51.100.7")).isEqualTo("9");
        assertThat(remaining(filter, "127.0.0.1", "198.51.100.7")).isEqualTo("8");
        var request = MockServerHttpRequest.get("/api/v1/events")
                .remoteAddress(new InetSocketAddress("127.0.0.1", 1234))
                .header("X-Forwarded-For", "203.0.113.9", "198.51.100.7").build();
        var exchange = MockServerWebExchange.from(request);
        filter.filter(exchange, ignored -> Mono.empty()).block();
        assertThat(exchange.getResponse().getHeaders().getFirst("X-RateLimit-Remaining")).isEqualTo("7");
    }

    @Test
    void insufficientForwardedEntriesFallBackToRemote() {
        GatewayRouteProperties properties = new GatewayRouteProperties();
        properties.getRateLimit().setRequestsPerMinute(10);
        properties.getRateLimit().setTrustedProxyHops(2);
        RateLimitGlobalFilter filter = new RateLimitGlobalFilter(properties);
        assertThat(remaining(filter, "127.0.0.1", "203.0.113.9")).isEqualTo("9");
        assertThat(remaining(filter, "127.0.0.1", null)).isEqualTo("8");
        assertThat(remaining(filter, "127.0.0.1", "203.0.113.9, 198.51.100.7")).isEqualTo("9");
        assertThat(remaining(filter, "127.0.0.1", "203.0.113.9, 192.0.2.1")).isEqualTo("8");
    }

    private static String remaining(RateLimitGlobalFilter filter, String remote, String forwarded) {
        var request = MockServerHttpRequest.get("/api/v1/events").remoteAddress(new InetSocketAddress(remote, 1234));
        if (forwarded != null) request.header("X-Forwarded-For", forwarded);
        var exchange = MockServerWebExchange.from(request.build());
        filter.filter(exchange, ignored -> Mono.empty()).block();
        return exchange.getResponse().getHeaders().getFirst("X-RateLimit-Remaining");
    }

    private static RateLimitGlobalFilter filter(int requestsPerMinute) {
        GatewayRouteProperties properties = new GatewayRouteProperties();
        properties.getRateLimit().setEnabled(true);
        properties.getRateLimit().setRequestsPerMinute(requestsPerMinute);
        return new RateLimitGlobalFilter(properties);
    }
}
