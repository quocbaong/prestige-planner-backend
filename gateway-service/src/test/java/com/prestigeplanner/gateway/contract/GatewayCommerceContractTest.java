package com.prestigeplanner.gateway.contract;
import com.prestigeplanner.gateway.GatewayServiceApplication;
import com.prestigeplanner.gateway.config.GatewayConfiguration;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;

import com.prestigeplanner.gateway.filter.*;
import com.prestigeplanner.gateway.ratelimit.RateLimitGlobalFilter;
import com.prestigeplanner.gateway.security.JwtVerificationGlobalFilter;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = GatewayServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GatewayCommerceContractTest {
    @Autowired
    private GatewayRouteProperties properties;

    @Test
    void commercePathsHaveExplicitServiceOwners() {
        Map<String, GatewayRouteProperties.RouteFlag> routes = properties.getRouteFlags().stream()
                .collect(Collectors.toMap(GatewayRouteProperties.RouteFlag::getId, Function.identity()));
        assertThat(routes).containsKeys(
                "ticket-service-event-ticket-types",
                "ticket-service-event-ticket-metrics",
                "ticket-service-event-ticket-report",
                "order-service-event-registrations",
                "order-service-attendee-registrations",
                "order-service-organizer-registrations",
                "order-service-organizer-order-metrics",
                "order-service-organizer-order-report",
                "order-service-admin-refunds-root",
                "order-service-admin-refunds",
                "ticket-service-public-checkin");
        assertThat(routes.get("ticket-service-event-ticket-types").getPath())
                .isEqualTo("/api/v1/organizer/events/*/ticket-types/**");
        assertThat(routes.get("ticket-service-event-ticket-metrics").getPath())
                .isEqualTo("/api/v1/organizer/events/*/ticket-metrics");
        assertThat(routes.get("ticket-service-event-ticket-report").getPath())
                .isEqualTo("/api/v1/organizer/events/*/ticket-report");
        assertThat(routes.get("order-service-event-registrations").getPath())
                .isEqualTo("/api/v1/events/*/registrations/**");
        assertThat(routes.get("order-service-attendee-registrations").getPath())
                .isEqualTo("/api/v1/attendee/registrations/**");
        assertThat(routes.get("order-service-reviewable-events").getPath())
                .isEqualTo("/api/v1/attendee/reviews/reviewable");
        assertThat(routes.get("order-service-reviewable-events").getTarget())
                .isEqualTo("http://localhost:8085");
        assertThat(routes.get("order-service-reviewable-events").getOrder())
                .isLessThan(routes.get("event-service-reviews").getOrder());
        assertThat(routes.get("order-service-organizer-registrations").getPath())
                .isEqualTo("/api/v1/organizer/events/*/registrations/**");
        assertThat(routes.get("order-service-organizer-order-metrics").getPath())
                .isEqualTo("/api/v1/organizer/events/*/order-metrics");
        assertThat(routes.get("order-service-organizer-order-report").getPath())
                .isEqualTo("/api/v1/organizer/events/*/order-report");
        assertThat(routes.get("order-service-admin-refunds-root").getPath())
                .isEqualTo("/api/v1/admin/refunds");
        assertThat(routes.get("order-service-admin-refunds").getPath())
                .isEqualTo("/api/v1/admin/refunds/**");
        assertThat(routes.get("ticket-service-public-checkin").getPath())
                .isEqualTo("/api/v1/tickets/**");
        assertThat(routes.get("ticket-service-event-ticket-types").getTarget())
                .isEqualTo("http://localhost:8084");
        assertThat(routes.get("ticket-service-event-ticket-metrics").getTarget())
                .isEqualTo("http://localhost:8084");
        assertThat(routes.get("ticket-service-event-ticket-report").getTarget())
                .isEqualTo("http://localhost:8084");
        assertThat(routes.get("order-service-event-registrations").getTarget())
                .isEqualTo("http://localhost:8085");
        assertThat(routes.get("order-service-attendee-registrations").getTarget())
                .isEqualTo("http://localhost:8085");
        assertThat(routes.get("order-service-organizer-registrations").getTarget())
                .isEqualTo("http://localhost:8085");
        assertThat(routes.get("order-service-organizer-order-metrics").getTarget())
                .isEqualTo("http://localhost:8085");
        assertThat(routes.get("order-service-organizer-order-report").getTarget())
                .isEqualTo("http://localhost:8085");
        assertThat(routes.get("order-service-admin-refunds-root").getTarget())
                .isEqualTo("http://localhost:8085");
        assertThat(routes.get("order-service-admin-refunds").getTarget())
                .isEqualTo("http://localhost:8085");
        assertThat(routes.get("ticket-service-public-checkin").getTarget())
                .isEqualTo("http://localhost:8084");
        assertThat(routes.values().stream()
                .filter(r -> List.of("ticket-service-event-ticket-types",
                        "ticket-service-event-ticket-metrics",
                        "ticket-service-event-ticket-report",
                        "order-service-event-registrations",
                        "order-service-attendee-registrations",
                        "order-service-organizer-registrations",
                        "order-service-organizer-order-metrics",
                        "order-service-organizer-order-report",
                        "order-service-admin-refunds-root",
                        "order-service-admin-refunds",
                        "ticket-service-public-checkin").contains(r.getId()))
                .allMatch(GatewayRouteProperties.RouteFlag::isEnabled)).isTrue();
        assertThat(routes.values().stream()
                .filter(GatewayRouteProperties.RouteFlag::isEnabled)
                .allMatch(r -> r.getOrder() < 1000)).isTrue();
    }
}

