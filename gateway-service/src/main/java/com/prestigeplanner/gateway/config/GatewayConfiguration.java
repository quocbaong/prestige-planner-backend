package com.prestigeplanner.gateway.config;

import com.prestigeplanner.gateway.filter.CorrelationIdFilter;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.gateway.config.HttpClientCustomizer;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsWebFilter;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

import java.time.Duration;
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

    /**
     * Caps how long the upstream client trusts a resolved address. Upstreams are containers addressed by
     * service name; a recreated container gets a new IP and the old one can be handed to another service.
     * Reactor Netty's DNS cache otherwise keeps Docker's 600s TTL, so the Gateway went on sending chat traffic
     * to the old IP (ai-service answered 404) until it was restarted. Negative answers get the same cap so a
     * service that was briefly down is found again as soon as it is back.
     */
    @Bean
    public HttpClientCustomizer upstreamDnsTtlCustomizer(
            @Value("${GATEWAY_UPSTREAM_DNS_TTL:5s}") Duration maxTtl) {
        return httpClient -> httpClient.resolver(spec -> spec
                .cacheMaxTimeToLive(maxTtl)
                .cacheNegativeTimeToLive(maxTtl));
    }

    @Bean
    public CorsWebFilter corsWebFilter(GatewayRouteProperties properties) {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(properties.getCors().getAllowedOrigins());
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of(
                HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE, HttpHeaders.ACCEPT,
                CorrelationIdFilter.HEADER, "Idempotency-Key", "ngrok-skip-browser-warning",
                // Sent by the Expo APK, which asks for its refresh token in the login body instead of
                // a cookie. Only a non-browser client sets it, but a preflight would block it anyway.
                "X-Client-Platform"));
        // The SPA calls the Gateway cross-origin (VITE_API_URL), so the browser hides every response header
        // not listed here. Retry-After drives the quota "try again at" UI; Location is the public GET of a 202.
        configuration.setExposedHeaders(List.of(CorrelationIdFilter.HEADER, HttpHeaders.RETRY_AFTER, HttpHeaders.LOCATION));
        configuration.setAllowCredentials(true);
        configuration.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return new CorsWebFilter(source);
    }
}
