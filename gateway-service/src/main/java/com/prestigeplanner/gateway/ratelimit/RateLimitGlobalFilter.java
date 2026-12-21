package com.prestigeplanner.gateway.ratelimit;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import com.prestigeplanner.gateway.filter.CorrelationIdFilter;
import com.prestigeplanner.gateway.security.JwtVerificationGlobalFilter;

import org.springframework.core.Ordered;
import org.springframework.beans.factory.annotation.Autowired;
import io.netty.util.NetUtil;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class RateLimitGlobalFilter implements GlobalFilter, Ordered {
    private static final String PAYMENT_WEBHOOK_PATH = "/api/v1/payments/webhooks/";
    private final GatewayRouteProperties.RateLimit configuration;
    private final Clock clock;
    private final AtomicLong lastSweepSecond = new AtomicLong(Long.MIN_VALUE);
    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

    @Autowired
    public RateLimitGlobalFilter(GatewayRouteProperties properties) {
        this(properties, Clock.systemUTC());
    }

    public RateLimitGlobalFilter(GatewayRouteProperties properties, Clock clock) {
        this.configuration = properties.getRateLimit();
        this.clock = clock;
    }

    @Override
    public int getOrder() { return -60; }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String path = exchange.getRequest().getPath().value();
        if (!configuration.isEnabled() || exchange.getRequest().getMethod() == null
                || path.startsWith("/actuator/") || path.startsWith(PAYMENT_WEBHOOK_PATH)) {
            // PayOS retries a callback through its own delivery machinery. A gateway 429 on this path
            // would make the money path depend on a per-IP request budget it cannot control.
            return chain.filter(exchange);
        }
        String key = clientKey(exchange);
        int limit = key.startsWith("guest-qr:")
                ? Math.max(configuration.getRequestsPerMinute(), configuration.getGuestQrRequestsPerMinute())
                : configuration.getRequestsPerMinute();
        long now = clock.instant().getEpochSecond();
        long lastSweep = lastSweepSecond.get();
        if (now > lastSweep && lastSweepSecond.compareAndSet(lastSweep, now)) {
            windows.entrySet().removeIf(entry -> now - entry.getValue().startedAt >= 60);
        }
        Window window = windows.compute(key, (ignored, current) -> {
            if (current == null || now - current.startedAt >= 60) return new Window(now, 1);
            return new Window(current.startedAt, current.count + 1);
        });
        exchange.getResponse().getHeaders().set("X-RateLimit-Limit", String.valueOf(limit));
        exchange.getResponse().getHeaders().set("X-RateLimit-Remaining",
                String.valueOf(Math.max(0, limit - window.count)));
        if (window.count > limit) {
            exchange.getResponse().getHeaders().set("Retry-After", "60");
            return JwtVerificationGlobalFilter.reject(exchange, HttpStatus.TOO_MANY_REQUESTS,
                    "Rate limit exceeded");
        }
        return chain.filter(exchange);
    }

    private String clientKey(ServerWebExchange exchange) {
        Object claims = exchange.getAttribute(JwtVerificationGlobalFilter.AUTHENTICATED_CLAIMS_ATTRIBUTE);
        if (claims instanceof org.springframework.security.oauth2.jwt.Jwt jwt) {
            String userId = jwt.getClaimAsString("userId");
            String subject = (userId != null && !userId.isBlank()) ? userId : jwt.getSubject();
            if (subject != null && !subject.isBlank()) return "user:" + subject;
        }
        String ip = null;
        int remainingHops = configuration.getTrustedProxyHops();
        if (remainingHops > 0) {
            List<String> headers = exchange.getRequest().getHeaders().get("X-Forwarded-For");
            if (headers != null) {
                for (int i = headers.size() - 1; i >= 0; i--) {
                    String[] entries = headers.get(i).split(",", -1);
                    if (remainingHops <= entries.length) {
                        String candidate = entries[entries.length - remainingHops].trim();
                        if (NetUtil.isValidIpV4Address(candidate) || NetUtil.isValidIpV6Address(candidate)) {
                            ip = candidate;
                        }
                        break;
                    }
                    remainingHops -= entries.length;
                }
            }
        }
        InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
        if (ip == null) ip = remote == null || remote.getAddress() == null ? "unknown" : remote.getAddress().getHostAddress();
        if (HttpMethod.GET.equals(exchange.getRequest().getMethod())
                && "/api/v1/tickets/guest-qr".equals(exchange.getRequest().getPath().value())) return "guest-qr:" + ip;
        return ip;
    }

    private record Window(long startedAt, int count) { }
}
