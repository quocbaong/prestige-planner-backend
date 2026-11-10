package com.prestigeplanner.gateway.unit;

import com.prestigeplanner.gateway.config.GatewayConfiguration;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayOptionalServiceRoutingTest {
    @Test
    void marketplaceAndChatAreDisabledByDefaultAndCannotFallThroughToLegacy() throws Exception {
        String yaml = Files.readString(Path.of("src", "main", "resources", "application.yml"));

        assertThat(yaml).contains(
                "id: marketplace-service-skeleton",
                "path: /api/v1/marketplace/**",
                "enabled: ${ROUTE_MARKETPLACE_SERVICE_ENABLED:false}",
                "id: chat-service-skeleton",
                "path: /api/v1/chat/**",
                "enabled: ${ROUTE_CHAT_SERVICE_ENABLED:false}");

        GatewayRouteProperties properties = new GatewayRouteProperties();
        properties.setRouteFlags(List.of(flag("marketplace-service-skeleton", false), flag("chat-service-skeleton", false)));
        assertThat(new GatewayConfiguration().enabledRouteFlags(properties)).isEmpty();
        assertThat(new GatewayConfiguration().enabledRouteFlags(properties)).isEmpty();
    }

    @Test
    void onlyAnIntentionalFlagCreatesTheSkeletonRoute() {
        GatewayRouteProperties properties = new GatewayRouteProperties();
        properties.setRouteFlags(List.of(flag("marketplace-service-skeleton", true), flag("chat-service-skeleton", false)));

        assertThat(new GatewayConfiguration().enabledRouteFlags(properties))
                .extracting(GatewayRouteProperties.RouteFlag::getId)
                .containsExactly("marketplace-service-skeleton");
    }

    @Test
    void chatHasExplicitWebSocketRouteAndNoLegacyCatchAll() throws Exception {
        String config = Files.readString(Path.of("src", "main", "java", "com", "prestigeplanner", "gateway", "config", "GatewayConfiguration.java"));
        assertThat(config).doesNotContain("legacy-api-v1", ".path(\"/api/v1/**\")");
        String yaml = Files.readString(Path.of("src", "main", "resources", "application.yml"));
        assertThat(yaml).contains("id: chat-service-websocket", "path: /api/v1/chat/socket/**",
                "target: ${CHAT_WEBSOCKET_URL:ws://localhost:8089}");
        assertThat(yaml.indexOf("id: chat-service-websocket")).isLessThan(yaml.indexOf("id: chat-service-skeleton"));
    }

    private static GatewayRouteProperties.RouteFlag flag(String id, boolean enabled) {
        GatewayRouteProperties.RouteFlag flag = new GatewayRouteProperties.RouteFlag();
        flag.setId(id);
        flag.setPath("/api/v1/" + id + "/**");
        flag.setTarget("http://service:8080");
        flag.setEnabled(enabled);
        flag.setOrder(20);
        return flag;
    }
}

