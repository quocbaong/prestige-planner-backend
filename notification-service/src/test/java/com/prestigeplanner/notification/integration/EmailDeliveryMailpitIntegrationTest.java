package com.prestigeplanner.notification.integration;

import com.prestigeplanner.notification.NotificationServiceApplication;
import com.prestigeplanner.notification.entity.EmailDelivery;
import com.prestigeplanner.notification.repository.EmailDeliveryRepository;
import com.prestigeplanner.notification.service.EmailDeliveryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(classes = NotificationServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.kafka.listener.auto-startup=false",
                "spring.flyway.enabled=false",
                "spring.jpa.hibernate.ddl-auto=create-drop",
                "prestigeplanner.notification.legacy-domain-topic-consumer-enabled=false"
        })
@ActiveProfiles("test")
class EmailDeliveryMailpitIntegrationTest {
    @Container
    static GenericContainer<?> mailpit = new GenericContainer<>("axllent/mailpit:v1.21")
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forListeningPort());

    @DynamicPropertySource
    static void smtp(DynamicPropertyRegistry registry) {
        registry.add("spring.mail.host", mailpit::getHost);
        registry.add("spring.mail.port", () -> mailpit.getMappedPort(1025));
    }

    @Autowired EmailDeliveryRepository deliveries;
    @Autowired EmailDeliveryService emailService;

    @Test
    void sendsHtmlThroughSmtpAndMailpitExposesRecipientSubjectAndBody() throws Exception {
        UUID id = UUID.randomUUID();
        deliveries.save(EmailDelivery.builder().id(id).dedupeKey("mailpit:" + id)
                .toAddress("recipient@example.test").subject("notification service SMTP")
                .template("raw-html").payload(Map.of("body", "<p>Mailpit notification body</p>"))
                .status("PENDING").attempts(0).createdAt(Instant.now()).build());

        emailService.send(id);

        HttpClient client = HttpClient.newHttpClient();
        String base = "http://" + mailpit.getHost() + ":" + mailpit.getMappedPort(8025);
        String list = awaitMessage(client, base + "/api/v1/messages");
        assertThat(list).contains("recipient@example.test", "notification service SMTP");
        Matcher idMatcher = Pattern.compile("\\\"ID\\\":\\\"([^\\\"]+)\\\"").matcher(list);
        assertThat(idMatcher.find()).isTrue();

        String message = get(client, base + "/api/v1/message/" + idMatcher.group(1));
        assertThat(message).contains("recipient@example.test", "notification service SMTP", "Mailpit notification body");
        assertThat(deliveries.findById(id)).get().extracting(EmailDelivery::getStatus).isEqualTo("SENT");
    }

    private static String get(HttpClient client, String url) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString()).body();
    }

    private static String awaitMessage(HttpClient client, String url) throws Exception {
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(10).toNanos();
        String response = get(client, url);
        while (System.nanoTime() < deadline && !response.contains("recipient@example.test")) {
            Thread.sleep(100);
            response = get(client, url);
        }
        return response;
    }
}
