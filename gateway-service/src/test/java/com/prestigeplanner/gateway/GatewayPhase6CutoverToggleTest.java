package com.prestigeplanner.gateway;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayPhase6CutoverToggleTest {
    private static final Set<String> COMMERCE_ROUTES = Set.of(
            "ticket-service-event-ticket-types",
            "ticket-service-event-ticket-metrics",
            "ticket-service-event-ticket-report",
            "ticket-service-public-checkin",
            "order-service-event-registrations",
            "order-service-attendee-registrations",
            "order-service-organizer-registrations",
            "order-service-organizer-order-metrics",
            "order-service-organizer-order-report");

    @Test
    void routeOnRegistersEveryPhase6WriterAndReadRoute() {
        GatewayRouteProperties properties = properties(true);
        Set<String> enabled = new GatewayConfiguration().enabledRouteFlags(properties).stream()
                .map(GatewayRouteProperties.RouteFlag::getId)
                .collect(java.util.stream.Collectors.toSet());

        assertThat(enabled).containsAll(COMMERCE_ROUTES);
        assertThat(enabled).doesNotContain("legacy-api-v1");
    }

    @Test
    void routeOffRemovesEveryPhase6SpecificRouteForLegacyFallback() {
        GatewayRouteProperties properties = properties(false);
        assertThat(new GatewayConfiguration().enabledRouteFlags(properties)).isEmpty();
    }

    private GatewayRouteProperties properties(boolean enabled) {
        GatewayRouteProperties properties = new GatewayRouteProperties();
        properties.setRouteFlags(COMMERCE_ROUTES.stream().map(id -> {
            GatewayRouteProperties.RouteFlag route = new GatewayRouteProperties.RouteFlag();
            route.setId(id);
            route.setPath("/api/v1/" + id);
            route.setTarget("http://service:8080");
            route.setEnabled(enabled);
            route.setOrder(7);
            return route;
        }).toList());
        return properties;
    }
}