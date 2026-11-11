package com.prestigeplanner.order.unit;

import com.prestigeplanner.order.config.OrderRestClientFactory;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderRestClientFactoryTest {
    @Test
    void aSlowPeerCannotHoldTheCallerPastTheReadTimeout() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/slow", exchange -> {
            try {
                Thread.sleep(1_000);
                byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/plain");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            MockEnvironment env = new MockEnvironment()
                    .withProperty("prestigeplanner.order.connect-timeout-ms", "100")
                    .withProperty("prestigeplanner.order.read-timeout-ms", "100");
            RestClient client = OrderRestClientFactory.create(env,
                    "http://127.0.0.1:" + server.getAddress().getPort());

            assertThatThrownBy(() -> client.get().uri("/slow").retrieve().body(String.class))
                    .isInstanceOf(ResourceAccessException.class);
        } finally {
            server.stop(0);
        }
    }
}
