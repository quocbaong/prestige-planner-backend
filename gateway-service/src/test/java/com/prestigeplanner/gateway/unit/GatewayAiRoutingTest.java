package com.prestigeplanner.gateway.unit;

import com.prestigeplanner.gateway.GatewayServiceApplication;
import com.prestigeplanner.gateway.config.GatewayConfiguration;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.context.TestPropertySource;
import reactor.core.publisher.Mono;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = GatewayServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GatewayAiRoutingTest {
    @Autowired
    private RouteLocator routeLocator;

    @Test
    void aiUpstreamRouteIsDisabledByDefaultAndCannotFallThroughToLegacy() {
        List<Route> routes = routeLocator.getRoutes().collectList().block();

        assertThat(routes).isNotNull();
        assertThat(routes).noneMatch(route -> route.getId().equals("ai-service-skeleton"));
        assertThat(routes).noneMatch(route -> route.getId().equals("ai-service-admin-settings"));
        assertThat(routes).noneMatch(route -> route.getId().contains("legacy"));
    }

    @Test
    void aiRouteIsCreatedOnlyWhenExplicitlyEnabled() {
        GatewayRouteProperties properties = new GatewayRouteProperties();
        GatewayRouteProperties.RouteFlag flag = new GatewayRouteProperties.RouteFlag();
        flag.setId("ai-service-skeleton");
        flag.setPath("/api/v1/ai/**");
        flag.setTarget("http://ai-service:8080");
        flag.setEnabled(true);
        flag.setOrder(20);
        properties.setRouteFlags(List.of(flag));

        assertThat(new GatewayConfiguration().enabledRouteFlags(properties))
                .extracting(GatewayRouteProperties.RouteFlag::getId)
                .containsExactly("ai-service-skeleton");
    }

    @Test
    void aiRouteRetainsItsExplicitPriorityWhenEnabled() {
        GatewayRouteProperties properties = new GatewayRouteProperties();
        GatewayRouteProperties.RouteFlag flag = new GatewayRouteProperties.RouteFlag();
        flag.setId("ai-service-skeleton");
        flag.setPath("/api/v1/ai/**");
        flag.setTarget("http://ai-service:8080");
        flag.setEnabled(true);
        flag.setOrder(20);
        properties.setRouteFlags(List.of(flag));

        assertThat(new GatewayConfiguration().enabledRouteFlags(properties).getFirst().getOrder())
                .isEqualTo(20);
    }

    @Nested
    @TestPropertySource(properties = {
            "ROUTE_AI_SERVICE_ENABLED=true",
            "AI_SERVICE_URL=http://ai-service:8090"
    })
    class WithAiRoutesEnabled {
        @Autowired
        private RouteLocator enabledRouteLocator;

        @Test
        void adminSettingsPostRoutesToAiService() {
            Route route = matchingRoute(MockServerHttpRequest.post("/api/v1/admin/settings/ai").build());

            assertThat(route).isNotNull();
            assertThat(route.getId()).isEqualTo("ai-service-admin-settings");
            assertThat(route.getUri()).hasToString("http://ai-service:8090");
            assertThat(route.getOrder()).isEqualTo(5);
            assertThat(matchingRoute(MockServerHttpRequest.post("/api/v1/admin/settings/ai/extra").build()))
                    .isNull();
        }

        @Test
        void organizerGenerationsPostUsesExistingAiRoute() {
            Route route = matchingRoute(MockServerHttpRequest.post("/api/v1/ai/organizer/generations").build());

            assertThat(route).isNotNull();
            assertThat(route.getId()).isEqualTo("ai-service-skeleton");
            assertThat(route.getUri()).hasToString("http://ai-service:8090");
        }

        private Route matchingRoute(MockServerHttpRequest request) {
            MockServerWebExchange exchange = MockServerWebExchange.from(request);
            return enabledRouteLocator.getRoutes()
                    .filterWhen(route -> Mono.from(route.getPredicate().apply(exchange)))
                    .blockFirst();
        }
    }
}

