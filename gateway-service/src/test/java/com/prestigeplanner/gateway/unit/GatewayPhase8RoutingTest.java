package com.prestigeplanner.gateway.unit;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayPhase8RoutingTest {
    @Test
    void dockerComposeCutsNotificationRoutesOverByDefault() throws Exception {
        String compose = Files.readString(Path.of("..", "docker-compose.yml"));
        assertThat(compose).contains(
                "NOTIFICATION_SERVICE_URL: http://notification-service:8080",
                "ROUTE_NOTIFICATION_SERVICE_ENABLED: ${ROUTE_NOTIFICATION_SERVICE_ENABLED:-true}",
                "notification-service: {condition: service_healthy}",
                "test: [\"CMD\", \"wget\", \"--no-verbose\", \"--tries=1\", \"--spider\", \"http://127.0.0.1:8080/actuator/health/readiness\"]");
    }

    @Test
    void notificationAndBroadcastRoutesHaveOneRollbackFlagAndNotificationTarget() throws Exception {
        String yaml = Files.readString(Path.of("src", "main", "resources", "application.yml"));
        assertThat(yaml).contains(
                "id: notification-service-notifications-root",
                "path: /api/v1/notifications",
                "id: notification-service-notifications",
                "path: /api/v1/notifications/**",
                "id: notification-service-admin-broadcast-root",
                "path: /api/v1/admin/broadcast",
                "id: notification-service-admin-broadcast",
                "path: /api/v1/admin/broadcast/**",
                "target: ${NOTIFICATION_SERVICE_URL:http://localhost:8088}",
                "enabled: ${ROUTE_NOTIFICATION_SERVICE_ENABLED:false}");
    }

    @Test
    void disabledPhase8FlagFallsThroughToLegacyApiRoute() throws Exception {
        String config = Files.readString(Path.of("src", "main", "java", "com", "prestigeplanner", "gateway", "config", "GatewayConfiguration.java"));
        assertThat(config).contains(
                ".filter(GatewayRouteProperties.RouteFlag::isEnabled)",
                "routes.route(\"legacy-api-v1\"",
                ".order(1000)",
                ".path(\"/api/v1/**\")",
                ".uri(properties.getLegacyUri())");
    }
}
