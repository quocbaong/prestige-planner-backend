package com.prestigeplanner.gateway.unit;

import com.prestigeplanner.gateway.GatewayServiceApplication;
import com.prestigeplanner.gateway.config.GatewayConfiguration;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = GatewayServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GatewayPhase10RoutingTest {
    @Autowired
    private RouteLocator routeLocator;

    @Test
    void aiUpstreamRouteIsDisabledByDefaultAndCannotFallThroughToLegacy() {
        List<Route> routes = routeLocator.getRoutes().collectList().block();

        assertThat(routes).isNotNull();
        assertThat(routes).noneMatch(route -> route.getId().equals("ai-service-skeleton"));
        assertThat(routes).anyMatch(route -> route.getId().equals("phase10-ai-disabled-ai-service-skeleton"));
        assertThat(routes).anyMatch(route -> route.getId().equals("legacy-api-v1"));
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
        assertThat(new GatewayConfiguration().unavailableAiRouteFlags(properties)).isEmpty();
    }

    @Test
    void aiRouteHasHigherPriorityThanLegacyFallbackWhenEnabled() {
        GatewayRouteProperties properties = new GatewayRouteProperties();
        GatewayRouteProperties.RouteFlag flag = new GatewayRouteProperties.RouteFlag();
        flag.setId("ai-service-skeleton");
        flag.setPath("/api/v1/ai/**");
        flag.setTarget("http://ai-service:8080");
        flag.setEnabled(true);
        flag.setOrder(20);
        properties.setRouteFlags(List.of(flag));

        assertThat(new GatewayConfiguration().enabledRouteFlags(properties).getFirst().getOrder())
                .isLessThan(1000);
    }
}
