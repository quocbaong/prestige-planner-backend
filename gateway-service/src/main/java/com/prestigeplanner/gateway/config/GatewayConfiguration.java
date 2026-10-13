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

    @Bean
    CorsWebFilter corsWebFilter(GatewayRouteProperties properties) {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(properties.getCors().getAllowedOrigins());
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of(
                HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE, HttpHeaders.ACCEPT,
                CorrelationIdFilter.HEADER, "Idempotency-Key", "ngrok-skip-browser-warning",
                // Sent by the Expo APK, which asks for its refresh token in the login body instead of
                // a cookie. Only a non-browser client sets it, but a preflight would block it anyway.
                "X-Client-Platform"));
        configuration.setExposedHeaders(List.of(CorrelationIdFilter.HEADER));
        configuration.setAllowCredentials(true);
        configuration.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return new CorsWebFilter(source);
    }
}
