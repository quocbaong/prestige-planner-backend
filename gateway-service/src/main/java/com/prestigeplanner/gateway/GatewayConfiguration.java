package com.prestigeplanner.gateway;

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

        // Specific routes have lower order values and are registered before the catch-all legacy route.
        enabledRouteFlags(properties).stream()
                .forEach(route -> routes.route(route.getId(), spec -> spec
                        .order(route.getOrder())
                        .path(route.getPath())
                        .uri(route.getTarget())));

        // WebSocket paths must win over /api/v1/** when a future chat route uses that prefix.
        routes.route("legacy-websocket", spec -> spec
                .order(-100)
                .path("/ws/**", "/api/v1/ws/**")
                .uri(properties.getLegacyWebsocketUri()));

        // Legacy remains the final fallback while Phase 5 routes are cut over explicitly.
        routes.route("legacy-api-v1", spec -> spec
                .order(1000)
                .path("/api/v1/**")
                .uri(properties.getLegacyUri()));

        return routes.build();
    }

    List<GatewayRouteProperties.RouteFlag> enabledRouteFlags(GatewayRouteProperties properties) {
        return properties.getRouteFlags().stream()
                .filter(GatewayRouteProperties.RouteFlag::isEnabled)
                .filter(route -> route.getPath() != null && route.getTarget() != null)
                .sorted(Comparator.comparingInt(GatewayRouteProperties.RouteFlag::getOrder)
                        .thenComparing(route -> route.getPath().length(), Comparator.reverseOrder()))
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
