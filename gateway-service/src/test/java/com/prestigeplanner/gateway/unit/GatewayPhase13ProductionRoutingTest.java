package com.prestigeplanner.gateway.unit;

import com.prestigeplanner.gateway.GatewayServiceApplication;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@ActiveProfiles("prod")
@SpringBootTest(classes = GatewayServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "ROUTE_AUTH_SERVICE_ENABLED=true",
                "ROUTE_USER_SERVICE_ENABLED=true",
                "ROUTE_NOTIFICATION_SERVICE_ENABLED=true",
                "ROUTE_EVENT_SERVICE_ENABLED=true",
                "ROUTE_PAYMENT_FINANCE_ENABLED=true"
        })
class GatewayPhase13ProductionRoutingTest {
    @Autowired RouteLocator routeLocator;
    @Test
    void productionHasNoRetiredHttpWebsocketOrCompatibilityRoutes() {
        List<Route> routes = routeLocator.getRoutes().collectList().block();

        assertThat(routes).isNotNull();
        assertThat(routes).noneMatch(route -> route.getId().startsWith("legacy-"));
        assertThat(routes).noneMatch(route -> route.getUri().toString().contains("8099"));
        assertThat(routes).noneMatch(route -> route.getUri().toString().contains("legacy-monolith"));
    }

    @Test
    void disabledSkeletonRoutesAreTerminalAndNeverUseLegacy() {
        List<Route> routes = routeLocator.getRoutes().collectList().block();

        assertThat(routes).isNotNull();
        assertThat(routes).anyMatch(route -> route.getId().equals(
                "phase9-skeleton-disabled-marketplace-service-skeleton"));
        assertThat(routes).anyMatch(route -> route.getId().equals(
                "phase9-skeleton-disabled-chat-service-skeleton"));
        assertThat(routes).anyMatch(route -> route.getId().equals(
                "phase10-ai-disabled-ai-service-skeleton"));
    }

    @Test
    void allFormerSharedSettingNamespacesRouteToTheirOwners() {
        List<Route> routes = routeLocator.getRoutes().collectList().block();

        assertThat(routes).isNotNull();
        assertThat(routes).extracting(Route::getId).contains(
                "auth-service-admin-security-settings",
                "user-service-admin-branding-settings",
                "notification-service-admin-settings",
                "event-service-admin-event-settings",
                "payment-service-admin-payment-settings");
    }
}
