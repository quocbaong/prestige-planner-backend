package com.prestigeplanner.gateway.unit;
import com.prestigeplanner.gateway.GatewayServiceApplication;
import com.prestigeplanner.gateway.config.GatewayConfiguration;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;

import com.prestigeplanner.gateway.filter.*;
import com.prestigeplanner.gateway.ratelimit.RateLimitGlobalFilter;
import com.prestigeplanner.gateway.security.JwtVerificationGlobalFilter;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = GatewayServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "ROUTE_EVENT_SERVICE_ENABLED=true",
                "EVENT_SERVICE_URL=http://event-service:8083",
                "ROUTE_TICKET_TYPES_ENABLED=true"
        })
class GatewayEventRoutingTest {
    @Autowired RouteLocator routeLocator;
    @Autowired GatewayRouteProperties properties;

    @Test
    void allEventActionRoutesAreExplicitAndEnabled() {
        Map<String, Route> routes = routeLocator.getRoutes().collectList().block().stream()
                .collect(Collectors.toMap(Route::getId, Function.identity()));
        for (String id : List.of("event-service-organizer-publish",
                "event-service-organizer-submit-approval",
                "event-service-organizer-toggle-sales",
                "event-service-organizer-metrics")) {
            assertThat(routes).containsKey(id);
            assertThat(routes.get(id).getOrder()).isLessThan(1000);
        }
    }

    @Test
    void organizerChecklistItemsGetRoutesToEventService() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .get("/api/v1/organizer/events/event-1/checklist-items").build());

        Route route = routeLocator.getRoutes()
                .filterWhen(candidate -> Mono.from(candidate.getPredicate().apply(exchange)))
                .blockFirst();

        assertThat(route).isNotNull();
        assertThat(route.getId()).isEqualTo("event-service-checklist-items");
        assertThat(route.getUri()).hasToString("http://event-service:8083");
        assertThat(route.getOrder()).isEqualTo(10);
    }

    @Test
    void citiesRouteIsForwardedWithoutAuthentication() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/events/cities").build());
        Route route = routeLocator.getRoutes()
                .filterWhen(candidate -> Mono.from(candidate.getPredicate().apply(exchange))).blockFirst();
        assertThat(route).isNotNull();
        assertThat(route.getId()).isEqualTo("event-service-public-events");
        var forwarded = new java.util.concurrent.atomic.AtomicBoolean();
        new JwtVerificationGlobalFilter(properties).filter(exchange, next -> {
            forwarded.set(true);
            return Mono.empty();
        }).block();
        assertThat(forwarded).isTrue();
    }

    @Test
    void ticketTypesRoutePrecedesEveryEventRoute() {
        Map<String, GatewayRouteProperties.RouteFlag> flags = properties.getRouteFlags().stream()
                .collect(Collectors.toMap(GatewayRouteProperties.RouteFlag::getId, Function.identity()));
        GatewayRouteProperties.RouteFlag ticket = flags.get("ticket-service-event-ticket-types");
        assertThat(ticket.getPath()).isEqualTo("/api/v1/organizer/events/*/ticket-types/**");
        assertThat(ticket.getOrder()).isLessThan(flags.get("event-service-organizer-publish").getOrder());
        assertThat(flags.values().stream().filter(f -> f.getId().startsWith("event-service")))
                .noneMatch(f -> "/api/v1/organizer/events/**".equals(f.getPath()));
    }
}

