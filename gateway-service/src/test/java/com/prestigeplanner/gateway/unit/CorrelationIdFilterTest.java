package com.prestigeplanner.gateway.unit;

import com.prestigeplanner.gateway.filter.CorrelationIdFilter;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every downstream service echoes X-Correlation-Id, and the Gateway copies downstream response headers by
 * adding them. Seen live 2026-11-18: "x-correlation-id: 3b83..., 3b83...". A client that reads the header
 * to quote it or search logs then gets "a, a". The response must carry exactly one value: the Gateway's.
 */
class CorrelationIdFilterTest {
    @Test
    void aDownstreamEchoDoesNotDuplicateTheResponseHeader() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .get("http://gateway.local/api/v1/chat/conversations")
                .header(CorrelationIdFilter.HEADER, "corr-1"));

        new CorrelationIdFilter().filter(exchange, forwarded -> {
            // What the routing filter does with the downstream response headers.
            forwarded.getResponse().getHeaders().add(CorrelationIdFilter.HEADER,
                    forwarded.getRequest().getHeaders().getFirst(CorrelationIdFilter.HEADER));
            return forwarded.getResponse().setComplete();
        }).block();

        assertThat(exchange.getResponse().getHeaders().get(CorrelationIdFilter.HEADER)).containsExactly("corr-1");
    }

    @Test
    void theGatewayValueWinsOverADifferentDownstreamValue() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .get("http://gateway.local/api/v1/chat/conversations")
                .header(CorrelationIdFilter.HEADER, "corr-1"));

        new CorrelationIdFilter().filter(exchange, forwarded -> {
            forwarded.getResponse().getHeaders().add(CorrelationIdFilter.HEADER, "downstream-own-id");
            return forwarded.getResponse().setComplete();
        }).block();

        assertThat(exchange.getResponse().getHeaders().get(CorrelationIdFilter.HEADER)).containsExactly("corr-1");
    }

    @Test
    void aResponseTheGatewayAnswersItselfStillCarriesTheId() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .get("http://gateway.local/api/v1/chat/conversations"));

        new CorrelationIdFilter().filter(exchange, forwarded -> forwarded.getResponse().setComplete()).block();

        assertThat(exchange.getResponse().getHeaders().get(CorrelationIdFilter.HEADER)).hasSize(1);
        assertThat(exchange.getResponse().getHeaders().getFirst(CorrelationIdFilter.HEADER)).isNotBlank();
    }
}
