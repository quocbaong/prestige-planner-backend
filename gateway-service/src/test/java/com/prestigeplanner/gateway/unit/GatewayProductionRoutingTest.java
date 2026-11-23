package com.prestigeplanner.gateway.unit;

import com.prestigeplanner.gateway.GatewayServiceApplication;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.context.ActiveProfiles;
import reactor.core.publisher.Mono;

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
class GatewayProductionRoutingTest {
    @Autowired RouteLocator routeLocator;

    @Test
    void vendorFinanceRoutesToTheSameServiceAsOrganizerFinance() {
        List<Route> routes = routeLocator.getRoutes().collectList().block();

        assertThat(routes).isNotNull();
        assertThat(routes).extracting(Route::getId).contains(
                "payment-service-organizer-finance", "payment-service-vendor-finance");
        Route organizer = routes.stream()
                .filter(route -> route.getId().equals("payment-service-organizer-finance")).findFirst().orElseThrow();
        Route vendor = routes.stream()
                .filter(route -> route.getId().equals("payment-service-vendor-finance")).findFirst().orElseThrow();

        assertThat(vendor.getUri()).isEqualTo(organizer.getUri());
        assertThat(vendor.getOrder()).isEqualTo(6);
        assertThat(Mono.from(vendor.getPredicate().apply(MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/vendor/finance/overview").build()))).block()).isTrue();
    }

    @Test
    void productionHasNoRetiredHttpWebsocketOrCompatibilityRoutes() {
        List<Route> routes = routeLocator.getRoutes().collectList().block();

        assertThat(routes).isNotNull();
        assertThat(routes).noneMatch(route -> route.getId().startsWith("legacy-"));
        assertThat(routes).noneMatch(route -> route.getUri().toString().contains("8099"));
        assertThat(routes).noneMatch(route -> route.getUri().toString().contains("legacy-monolith"));
    }

    @Test
    void disabledOptionalRoutesAreNotPublished() {
        List<Route> routes = routeLocator.getRoutes().collectList().block();

        assertThat(routes).isNotNull();
        assertThat(routes).noneMatch(route -> route.getId().equals("marketplace-service-skeleton"));
        assertThat(routes).noneMatch(route -> route.getId().equals("chat-service-skeleton"));
        assertThat(routes).noneMatch(route -> route.getId().equals("chat-service-websocket"));
        assertThat(routes).noneMatch(route -> route.getId().equals("ai-service-skeleton"));
    }

    @Test
    void allFormerSharedSettingNamespacesRouteToTheirOwners() {
        List<Route> routes = routeLocator.getRoutes().collectList().block();

        assertThat(routes).isNotNull();
        assertThat(routes).extracting(Route::getId).contains(
                "auth-service-admin-security-settings",
                "auth-service-admin-user-role",
                "auth-service-admin-user-role-revoke",
                "auth-service-admin-user-status",
                "user-service-admin-upgrade-requests-root",
                "user-service-admin-upgrade-requests",
                "user-service-admin-role-revocation-requests-root",
                "user-service-admin-role-revocation-requests",
                "user-service-admin-branding-settings",
                "notification-service-admin-settings",
                "event-service-admin-event-settings",
                "payment-service-admin-payment-settings");
    }
}

