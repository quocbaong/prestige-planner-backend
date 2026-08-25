package com.prestigeplanner.gateway.unit;
import com.prestigeplanner.gateway.GatewayServiceApplication;
import com.prestigeplanner.gateway.config.GatewayConfiguration;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import com.prestigeplanner.gateway.controller.Phase6RouteUnavailableController;
import com.prestigeplanner.gateway.filter.*;
import com.prestigeplanner.gateway.ratelimit.RateLimitGlobalFilter;
import com.prestigeplanner.gateway.security.JwtVerificationGlobalFilter;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayPhase6RollbackRouteTest {
    @Test
    void onlyMicroserviceReadRoutesGetExplicitUnavailableFallback() {
        GatewayRouteProperties properties = new GatewayRouteProperties();
        properties.setRouteFlags(List.of(flag("ticket-service-event-ticket-metrics", false),
                flag("ticket-service-event-ticket-report", false),
                flag("order-service-organizer-order-metrics", false),
                flag("order-service-organizer-order-report", false),
                flag("ticket-service-event-ticket-types", false)));

        assertThat(new GatewayConfiguration().unavailableReadRouteFlags(properties))
                .extracting(GatewayRouteProperties.RouteFlag::getId)
                .containsExactlyInAnyOrder(
                        "ticket-service-event-ticket-metrics",
                        "ticket-service-event-ticket-report",
                        "order-service-organizer-order-metrics",
                        "order-service-organizer-order-report");
    }

    @Test
    void unavailableContractReturns503() {
        WebTestClient.bindToController(new Phase6RouteUnavailableController()).build()
                .get().uri(uriBuilder -> uriBuilder.path("/internal/phase6/unavailable")
                        .queryParam("phase6Route", "ticket-service-event-ticket-report").build())
                .exchange()
                .expectStatus().isEqualTo(503)
                .expectBody()
                .jsonPath("$.code").isEqualTo("PHASE6_ROUTE_UNAVAILABLE")
                .jsonPath("$.route").isEqualTo("ticket-service-event-ticket-report");
    }

    private static GatewayRouteProperties.RouteFlag flag(String id, boolean enabled) {
        GatewayRouteProperties.RouteFlag flag = new GatewayRouteProperties.RouteFlag();
        flag.setId(id);
        flag.setPath("/api/v1/organizer/events/*/" + id);
        flag.setTarget("http://service:8080");
        flag.setEnabled(enabled);
        return flag;
    }
}
