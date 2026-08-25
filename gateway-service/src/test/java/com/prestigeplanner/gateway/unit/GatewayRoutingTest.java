package com.prestigeplanner.gateway.unit;
import com.prestigeplanner.gateway.GatewayServiceApplication;
import com.prestigeplanner.gateway.config.GatewayConfiguration;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import com.prestigeplanner.gateway.controller.Phase6RouteUnavailableController;
import com.prestigeplanner.gateway.filter.*;
import com.prestigeplanner.gateway.ratelimit.RateLimitGlobalFilter;
import com.prestigeplanner.gateway.security.JwtVerificationGlobalFilter;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        classes = GatewayServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "prestigeplanner.gateway.route-flags[0].id=events-new",
                "prestigeplanner.gateway.route-flags[0].path=/api/v1/events/**",
                "prestigeplanner.gateway.route-flags[0].target=http://event-service:8080",
                "prestigeplanner.gateway.route-flags[0].enabled=true",
                "prestigeplanner.gateway.route-flags[0].order=10"
        })
class GatewayRoutingTest {
    @Autowired
    private RouteLocator routeLocator;

    @Test
    void enabledSpecificRoutePrecedesLegacyCatchAll() {
        List<Route> routes = routeLocator.getRoutes().collectList().block();
        assertThat(routes).isNotNull();
        Route selected = routes.stream().filter(route -> route.getId().equals("events-new")).findFirst().orElseThrow();
        Route fallback = routes.stream().filter(route -> route.getId().equals("legacy-api-v1")).findFirst().orElseThrow();
        assertThat(selected.getOrder()).isLessThan(fallback.getOrder());
    }

    @Test
    void disabledSpecificRouteRollsBackToLegacyCatchAll() {
        GatewayRouteProperties properties = new GatewayRouteProperties();
        GatewayRouteProperties.RouteFlag flag = new GatewayRouteProperties.RouteFlag();
        flag.setPath("/api/v1/events/**");
        flag.setTarget("http://event-service:8080");
        flag.setEnabled(false);
        properties.setRouteFlags(List.of(flag));

        // Rollback is a config-only operation: disabling the flag removes the specific route.
        assertThat(new GatewayConfiguration().enabledRouteFlags(properties)).isEmpty();
        List<Route> routes = routeLocator.getRoutes().collectList().block();
        assertThat(routes).isNotNull();
        assertThat(routes).anyMatch(route -> route.getId().equals("legacy-api-v1"));
    }
}
