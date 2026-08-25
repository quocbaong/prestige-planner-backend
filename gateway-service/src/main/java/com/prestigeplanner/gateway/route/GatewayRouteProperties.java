package com.prestigeplanner.gateway.route;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import com.prestigeplanner.gateway.filter.CorrelationIdFilter;
import com.prestigeplanner.gateway.security.JwtVerificationGlobalFilter;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

@ConfigurationProperties(prefix = "prestigeplanner.gateway")
public class GatewayRouteProperties {
    private String legacyUri = "http://localhost:8099";
    private String legacyWebsocketUri = "ws://localhost:8099";
    private long maxRequestSizeBytes = 10 * 1024 * 1024;
    private RateLimit rateLimit = new RateLimit();
    private Cors cors = new Cors();
    private Jwt jwt = new Jwt();
    private List<RouteFlag> routeFlags = new ArrayList<>();

    public String getLegacyUri() { return legacyUri; }
    public void setLegacyUri(String legacyUri) { this.legacyUri = legacyUri; }
    public String getLegacyWebsocketUri() { return legacyWebsocketUri; }
    public void setLegacyWebsocketUri(String legacyWebsocketUri) { this.legacyWebsocketUri = legacyWebsocketUri; }
    public long getMaxRequestSizeBytes() { return maxRequestSizeBytes; }
    public void setMaxRequestSizeBytes(long maxRequestSizeBytes) { this.maxRequestSizeBytes = maxRequestSizeBytes; }
    public RateLimit getRateLimit() { return rateLimit; }
    public void setRateLimit(RateLimit rateLimit) { this.rateLimit = rateLimit; }
    public Cors getCors() { return cors; }
    public void setCors(Cors cors) { this.cors = cors; }
    public Jwt getJwt() { return jwt; }
    public void setJwt(Jwt jwt) { this.jwt = jwt; }
    public List<RouteFlag> getRouteFlags() { return routeFlags; }
    public void setRouteFlags(List<RouteFlag> routeFlags) { this.routeFlags = routeFlags; }

    public static class RateLimit {
        private boolean enabled = true;
        private int requestsPerMinute = 120;
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public int getRequestsPerMinute() { return requestsPerMinute; }
        public void setRequestsPerMinute(int requestsPerMinute) { this.requestsPerMinute = requestsPerMinute; }
    }

    public static class Cors {
        private List<String> allowedOrigins = new ArrayList<>(List.of("http://localhost:5173"));
        public List<String> getAllowedOrigins() { return allowedOrigins; }
        public void setAllowedOrigins(List<String> allowedOrigins) { this.allowedOrigins = allowedOrigins; }
    }

    public static class Jwt {
        private String jwkSetUri = "http://localhost:8081/.well-known/jwks.json";
        private String issuer = "http://localhost:8081";
        private boolean acceptLegacyHmac = true;
        private String legacySecret = "dev-secret-key-minimum-32-characters-long";
        public String getJwkSetUri() { return jwkSetUri; }
        public void setJwkSetUri(String jwkSetUri) { this.jwkSetUri = jwkSetUri; }
        public String getIssuer() { return issuer; }
        public void setIssuer(String issuer) { this.issuer = issuer; }
        public boolean isAcceptLegacyHmac() { return acceptLegacyHmac; }
        public void setAcceptLegacyHmac(boolean acceptLegacyHmac) { this.acceptLegacyHmac = acceptLegacyHmac; }
        public String getLegacySecret() { return legacySecret; }
        public void setLegacySecret(String legacySecret) { this.legacySecret = legacySecret; }
    }

    public static class RouteFlag {
        private String id;
        private String path;
        private String target;
        private boolean enabled;
        private int order = 10;
        public String getId() { return id; }
        public void setId(String id) { this.id = id; }
        public String getPath() { return path; }
        public void setPath(String path) { this.path = path; }
        public String getTarget() { return target; }
        public void setTarget(String target) { this.target = target; }
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public int getOrder() { return order; }
        public void setOrder(int order) { this.order = order; }
    }
}