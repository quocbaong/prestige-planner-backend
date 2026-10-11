package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.client.UserDirectoryClient;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * M3, second half: the client carried no timeout at all, so a user-service that accepted the
 * connection and then hung blocked the calling thread for as long as it cared to. This mirrors the
 * stand-in-server pattern auth-service uses to prove the same thing (AuthTokenPathTest).
 */
class UserDirectoryClientTest {
    /** Far longer than any timeout the client should carry. */
    private static final Duration SERVER_STALL = Duration.ofSeconds(5);

    private HttpServer userService;

    @AfterEach
    void stopUserService() {
        if (userService != null) {
            userService.stop(0);
        }
    }

    @Test
    void abandonsAUserServiceThatAcceptsTheConnectionThenHangs() throws IOException {
        userService = stallingUserService();
        UserDirectoryClient client = new UserDirectoryClient(
                RestClient.builder(), "http://127.0.0.1:" + userService.getAddress().getPort(), 500, 300);

        long startedAt = System.nanoTime();
        assertThatThrownBy(() -> client.email(UUID.randomUUID())).isInstanceOf(RestClientException.class);

        assertThat(Duration.ofNanos(System.nanoTime() - startedAt))
                .as("a hung user-service must not hold the caller for the whole stall")
                .isLessThan(SERVER_STALL);
    }

    private static HttpServer stallingUserService() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable);
            thread.setDaemon(true);
            return thread;
        }));
        server.createContext("/internal/users", exchange -> {
            sleep(SERVER_STALL.toMillis());
            byte[] body = "{\"email\":\"organizer@example.test\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        return server;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
