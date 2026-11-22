package com.prestigeplanner.gateway.unit;

import com.prestigeplanner.gateway.GatewayServiceApplication;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = GatewayServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GatewayUploadRoutingTest {
    private static final AtomicLong receivedBytes = new AtomicLong();
    private static final DisposableServer upstream = HttpServer.create().host("127.0.0.1").port(0)
            .handle((request, response) -> request.receive().map(buffer -> (long) buffer.readableBytes())
                    .reduce(0L, Long::sum).flatMap(count -> {
                        receivedBytes.set(count);
                        return response.sendString(reactor.core.publisher.Mono.just("received")).then();
                    })).bindNow();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("ROUTE_USER_SERVICE_ENABLED", () -> "true");
        registry.add("USER_SERVICE_URL", () -> "http://127.0.0.1:" + upstream.port());
    }

    @Autowired WebTestClient client;

    @AfterAll
    static void stopUpstream() { upstream.disposeNow(); }

    @Test
    void multipartRequestsPassThroughAtTheLimitAndOversizedContentLengthIsRejected() {
        for (int size : new int[]{10 * 1024 * 1024 + 512 * 1024, 11 * 1024 * 1024}) {
            byte[] body = multipartBody(size);
            client.post().uri("/api/v1/users/me/upgrade-requests")
                    .contentType(MediaType.parseMediaType("multipart/form-data; boundary=boundary"))
                    .contentLength(body.length).bodyValue(body).exchange()
                    .expectStatus().isOk().expectBody(String.class).isEqualTo("received");
            assertThat(receivedBytes).hasValue(size);
        }
        byte[] oversized = multipartBody(12 * 1024 * 1024);
        client.post().uri("/api/v1/users/me/upgrade-requests")
                .contentType(MediaType.parseMediaType("multipart/form-data; boundary=boundary"))
                .contentLength(oversized.length).bodyValue(oversized).exchange()
                .expectStatus().isEqualTo(413);
        assertThat(receivedBytes).hasValue(11 * 1024 * 1024);
    }

    private static byte[] multipartBody(int size) {
        byte[] prefix = ("--boundary\r\nContent-Disposition: form-data; name=\"document\"; filename=\"proof.pdf\"\r\n"
                + "Content-Type: application/pdf\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        byte[] suffix = "\r\n--boundary--\r\n".getBytes(StandardCharsets.US_ASCII);
        byte[] body = new byte[size];
        System.arraycopy(prefix, 0, body, 0, prefix.length);
        System.arraycopy(suffix, 0, body, size - suffix.length, suffix.length);
        return body;
    }
}
