package com.prestigeplanner.gateway.unit;

import com.prestigeplanner.gateway.config.GatewayConfiguration;
import org.junit.jupiter.api.Test;
import reactor.netty.http.client.HttpClient;
import reactor.netty.transport.NameResolverProvider;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Upstreams are Docker containers addressed by service name. When a container is recreated it gets a new IP,
 * and the old IP may go to another service. Reactor Netty's own DNS cache honours the record TTL (Docker
 * answers 600s), so without a cap the Gateway kept sending chat traffic to the old IP — once to ai-service,
 * which answered 404 — until it was restarted. The cap bounds how long a stale address can be used.
 */
class GatewayUpstreamDnsTtlTest {
    @Test
    void upstreamClientCapsTheDnsCacheAtTheConfiguredTtl() {
        HttpClient client = new GatewayConfiguration()
                .upstreamDnsTtlCustomizer(Duration.ofSeconds(5))
                .customize(HttpClient.create());

        NameResolverProvider resolver = client.configuration().getNameResolverProvider();
        assertThat(resolver).isNotNull();
        assertThat(resolver.cacheMaxTimeToLive()).isEqualTo(Duration.ofSeconds(5));
        assertThat(resolver.cacheNegativeTimeToLive()).isLessThanOrEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void anUncustomizedClientHasNoSuchCap() {
        NameResolverProvider resolver = HttpClient.create().configuration().getNameResolverProvider();

        assertThat(resolver == null || resolver.cacheMaxTimeToLive().compareTo(Duration.ofSeconds(5)) > 0).isTrue();
    }
}
