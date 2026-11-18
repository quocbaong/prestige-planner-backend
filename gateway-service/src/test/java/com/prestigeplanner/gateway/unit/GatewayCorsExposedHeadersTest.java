package com.prestigeplanner.gateway.unit;

import com.prestigeplanner.gateway.config.GatewayConfiguration;
import com.prestigeplanner.gateway.filter.CorrelationIdFilter;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The SPA reaches the Gateway cross-origin, locally (5173 -> 8080) and in production. A browser only lets
 * script read response headers named in Access-Control-Expose-Headers, so without this the AI quota
 * Retry-After and the retry 202 Location reach the network tab but never the app. curl and Node tests
 * cannot see that loss; this test drives the real CORS filter with a browser Origin.
 */
class GatewayCorsExposedHeadersTest {
    @Test
    void crossOriginResponseExposesRetryAfterLocationAndCorrelationId() {
        GatewayRouteProperties properties = new GatewayRouteProperties();
        properties.getCors().setAllowedOrigins(List.of("https://app.example.test"));
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("http://gateway.local/api/v1/chat/conversations/c/ai-runs/r/retry")
                .header(HttpHeaders.ORIGIN, "https://app.example.test"));

        new GatewayConfiguration().corsWebFilter(properties).filter(exchange, ignored -> Mono.empty()).block();

        HttpHeaders headers = exchange.getResponse().getHeaders();
        assertThat(headers.getAccessControlAllowOrigin()).isEqualTo("https://app.example.test");
        assertThat(headers.getAccessControlExposeHeaders())
                .contains(HttpHeaders.RETRY_AFTER, HttpHeaders.LOCATION, CorrelationIdFilter.HEADER);
    }

    @Test
    void anOriginOutsideTheConfiguredListGetsNoCorsGrant() {
        GatewayRouteProperties properties = new GatewayRouteProperties();
        properties.getCors().setAllowedOrigins(List.of("https://app.example.test"));
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .get("http://gateway.local/api/v1/chat/conversations")
                .header(HttpHeaders.ORIGIN, "https://evil.example.test"));

        new GatewayConfiguration().corsWebFilter(properties).filter(exchange, ignored -> Mono.empty()).block();

        assertThat(exchange.getResponse().getHeaders().getAccessControlAllowOrigin()).isNull();
        assertThat(exchange.getResponse().getHeaders().getAccessControlExposeHeaders()).isEmpty();
    }
}
