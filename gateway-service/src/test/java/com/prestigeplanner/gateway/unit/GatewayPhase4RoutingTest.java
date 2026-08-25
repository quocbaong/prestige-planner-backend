package com.prestigeplanner.gateway.unit;
import com.prestigeplanner.gateway.GatewayServiceApplication;
import com.prestigeplanner.gateway.config.GatewayConfiguration;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import com.prestigeplanner.gateway.controller.Phase6RouteUnavailableController;
import com.prestigeplanner.gateway.filter.*;
import com.prestigeplanner.gateway.ratelimit.RateLimitGlobalFilter;
import com.prestigeplanner.gateway.security.JwtVerificationGlobalFilter;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.route.RouteLocator;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes=GatewayServiceApplication.class,webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties={"ROUTE_AUTH_SERVICE_ENABLED=true","ROUTE_USER_SERVICE_ENABLED=true","ROUTE_USER_FEEDBACK_ENABLED=true"})
class GatewayPhase4RoutingTest {
    @Autowired RouteLocator routes;
    @Test void phase4RoutesPrecedeRollbackFallback(){
        var all=routes.getRoutes().collectList().block();
        assertThat(all).extracting(r->r.getId()).contains("auth-service-auth","user-service-users","user-service-admin-feedback","legacy-api-v1");
        int fallback=all.stream().filter(r->r.getId().equals("legacy-api-v1")).findFirst().orElseThrow().getOrder();
        assertThat(all.stream().filter(r->r.getId().startsWith("auth-service")||r.getId().startsWith("user-service")).allMatch(r->r.getOrder()<fallback)).isTrue();
    }
}
