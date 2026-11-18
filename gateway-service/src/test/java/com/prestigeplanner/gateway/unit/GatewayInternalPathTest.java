package com.prestigeplanner.gateway.unit;

import com.prestigeplanner.gateway.security.PublicBoundaryWebFilter;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayInternalPathTest {
    @Test
    void internalPathsNeverReachHandlerForEitherMethod() {
        AtomicInteger calls = new AtomicInteger();
        WebTestClient client = WebTestClient.bindToWebHandler(exchange -> {
            calls.incrementAndGet();
            return exchange.getResponse().setComplete();
        }).webFilter(new PublicBoundaryWebFilter()).build();
        for (String path : new String[]{"/internal/v1/runs", "/api/v1/internal/ai-read/orders/search"}) {
            for (HttpMethod method : new HttpMethod[]{HttpMethod.GET, HttpMethod.POST}) {
                client.method(method).uri(path).header("Authorization", "Bearer token")
                        .header("X-Correlation-Id", "test-correlation")
                        .exchange().expectStatus().isEqualTo(HttpStatus.NOT_FOUND)
                        .expectHeader().contentTypeCompatibleWith("application/json")
                        .expectBody().json("""
                                {"code":"RESOURCE_NOT_FOUND","message":"Resource not found",
                                 "correlationId":"test-correlation","details":[]}
                                """, true);
            }
        }
        assertThat(calls).hasValue(0);
    }

    @Test
    void stripsClientGrantBeforeForwarding() {
        AtomicInteger calls = new AtomicInteger();
        WebTestClient client = WebTestClient.bindToWebHandler(exchange -> {
            calls.incrementAndGet();
            assertThat(exchange.getRequest().getHeaders().containsKey("X-AI-Execution-Grant")).isFalse();
            assertThat(exchange.getRequest().getHeaders().getFirst("X-Other")).isEqualTo("retained");
            return Mono.empty();
        }).webFilter(new PublicBoundaryWebFilter()).build();
        client.get().uri("/api/v1/events").header("x-ai-execution-grant", "client-value")
                .header("X-Other", "retained").exchange().expectStatus().isOk();
        assertThat(calls).hasValue(1);
    }
}
