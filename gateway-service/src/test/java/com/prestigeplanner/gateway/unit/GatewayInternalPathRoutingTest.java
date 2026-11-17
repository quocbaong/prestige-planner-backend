package com.prestigeplanner.gateway.unit;

import com.prestigeplanner.gateway.GatewayServiceApplication;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = GatewayServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(GatewayInternalPathRoutingTest.Routes.class)
class GatewayInternalPathRoutingTest {
    private static final AtomicInteger calls = new AtomicInteger();
    private static final AtomicReference<String> grant = new AtomicReference<>();
    private static final DisposableServer upstream = HttpServer.create().host("127.0.0.1").port(0)
            .handle((request, response) -> {
                calls.incrementAndGet();
                grant.set(request.requestHeaders().get("X-AI-Execution-Grant"));
                return response.sendString(reactor.core.publisher.Mono.just("upstream"));
            }).bindNow();

    @Autowired WebTestClient client;

    @AfterAll
    static void stopUpstream() { upstream.disposeNow(); }

    @Test
    void blocksInternalPathsEvenWhenCatchAllRouteIsEnabledAndStripsGrantOnForwarding() {
        for (String path : new String[]{"/internal/v1/runs", "/api/v1/internal/ai-read/orders/search"}) {
            for (HttpMethod method : new HttpMethod[]{HttpMethod.GET, HttpMethod.POST}) {
                client.method(method).uri(path).exchange().expectStatus().isNotFound();
            }
        }
        assertThat(calls).hasValue(0);
        client.get().uri("/boundary-test").header("X-AI-Execution-Grant", "client-value")
                .exchange().expectStatus().isOk().expectBody(String.class).isEqualTo("upstream");
        assertThat(calls).hasValue(1);
        assertThat(grant.get()).isNull();
    }

    @TestConfiguration
    static class Routes {
        @Bean
        RouteLocator boundaryTestRoute(RouteLocatorBuilder builder) {
            return builder.routes().route("boundary-test", route -> route.order(-10000).path("/**")
                    .uri("http://127.0.0.1:" + upstream.port())).build();
        }
    }
}
