package com.prestigeplanner.gateway.config;

import com.prestigeplanner.gateway.filter.CorrelationIdFilter;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsWebFilter;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

import java.util.Comparator;
import java.util.List;

@Configuration
@EnableConfigurationProperties(GatewayRouteProperties.class)
public class GatewayConfiguration {
    @Bean
    RouteLocator gatewayRoutes(RouteLocatorBuilder builder, GatewayRouteProperties properties) {
        RouteLocatorBuilder.Builder routes = builder.routes();

        enabledRouteFlags(properties).stream()
                .forEach(route -> routes.route(route.getId(), spec -> spec
                        .order(route.getOrder())
                        .path(route.getPath())
                        .uri(route.getTarget())));

        unavailableReadRouteFlags(properties).forEach(route -> routes.route(
                "phase6-unavailable-" + route.getId(), spec -> spec
                        .order(9)
                        .path(route.getPath())
                        .filters(filters -> filters
                                .setPath("/internal/phase6/unavailable")
                                .addRequestParameter("phase6Route", route.getId()))
                        .uri("forward:/internal/phase6/unavailable")));

        unavailableAiRouteFlags(properties).forEach(route -> routes.route(
                "phase10-ai-disabled-" + route.getId(), spec -> spec
                        .order(9)
                        .path(route.getPath())
                        .filters(filters -> filters
                                .setPath("/internal/phase10/ai-unavailable")
                                .addRequestParameter("aiRoute", route.getId()))
                        .uri("forward:/internal/phase10/ai-unavailable")));

        unavailablePhase9RouteFlags(properties).forEach(route -> routes.route(
                "phase9-skeleton-disabled-" + route.getId(), spec -> spec
                        .order(9)
                        .path(route.getPath())
                        .filters(filters -> filters
                                .setPath("/internal/phase9/skeleton-unavailable")
                                .addRequestParameter("skeletonRoute", route.getId()))
                        .uri("forward:/internal/phase9/skeleton-unavailable")));

        return routes.build();
    }

    public List<GatewayRouteProperties.RouteFlag> enabledRouteFlags(GatewayRouteProperties properties) {
        return properties.getRouteFlags().stream()
                .filter(GatewayRouteProperties.RouteFlag::isEnabled)
                .filter(route -> route.getPath() != null && route.getTarget() != null)
                .sorted(Comparator.comparingInt(GatewayRouteProperties.RouteFlag::getOrder)
                        .thenComparing(route -> route.getPath().length(), Comparator.reverseOrder()))
                .toList();
    }

    public List<GatewayRouteProperties.RouteFlag> unavailableReadRouteFlags(GatewayRouteProperties properties) {
        return properties.getRouteFlags().stream()
                .filter(route -> !route.isEnabled())
                .filter(route -> route.getId() != null)
                .filter(route -> route.getId().equals("ticket-service-event-ticket-metrics")
                        || route.getId().equals("ticket-service-event-ticket-report")
                        || route.getId().equals("order-service-organizer-order-metrics")
                        || route.getId().equals("order-service-organizer-order-report"))
                .filter(route -> route.getPath() != null)
                .toList();
    }

    public List<GatewayRouteProperties.RouteFlag> unavailableAiRouteFlags(GatewayRouteProperties properties) {
        return properties.getRouteFlags().stream()
                .filter(route -> !route.isEnabled())
                .filter(route -> "ai-service-skeleton".equals(route.getId()))
                .filter(route -> route.getPath() != null)
                .toList();
    }

    public List<GatewayRouteProperties.RouteFlag> unavailablePhase9RouteFlags(GatewayRouteProperties properties) {
        return properties.getRouteFlags().stream()
                .filter(route -> !route.isEnabled())
                .filter(route -> route.getId() != null)
                .filter(route -> route.getId().equals("marketplace-service-skeleton")
                        || route.getId().equals("chat-service-skeleton"))
                .filter(route -> route.getPath() != null)
                .toList();
    }

    @Bean
    CorsWebFilter corsWebFilter(GatewayRouteProperties properties) {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(properties.getCors().getAllowedOrigins());
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of(
                HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE, HttpHeaders.ACCEPT,
                CorrelationIdFilter.HEADER, "ngrok-skip-browser-warning"));
        configuration.setExposedHeaders(List.of(CorrelationIdFilter.HEADER));
        configuration.setAllowCredentials(true);
        configuration.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return new CorsWebFilter(source);
    }
}
