package com.prestigeplanner.payment.integration;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.payment.PaymentServiceApplication;
import com.prestigeplanner.payment.provider.PaymentProvider;
import com.prestigeplanner.payment.provider.WebhookVerification;
import com.prestigeplanner.payment.repository.PaymentAuthorizationRepository;
import com.prestigeplanner.payment.service.PaymentFinanceService;
import com.prestigeplanner.payment.service.PaymentWebhookService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The property that makes a webhook endpoint safe to expose: a gateway retries until it sees a 2xx, so the
 * same delivery will arrive more than once, sometimes twice at the same instant. These tests fire the same
 * payload from several threads at once -- a sequential replay proves nothing here, because the second call
 * would find the first one's committed row and never exercise the conflict path at all.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(classes = PaymentServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate",
                "prestigeplanner.payment.persistence-enabled=true",
                "prestigeplanner.payment.payos.client-id=test-client",
                "prestigeplanner.payment.payos.api-key=test-api-key",
                "prestigeplanner.payment.payos.checksum-key=test-checksum-key",
                "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.security.oauth2.resource.servlet.JwtDecoderProviderConfiguration"})
@Import(PaymentWebhookIdempotencyIntegrationTest.StubGatewayConfiguration.class)
class PaymentWebhookIdempotencyIntegrationTest {
    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("payment_db").withUsername("payment_owner").withPassword("payment_password");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.flyway.url", postgres::getJdbcUrl);
        registry.add("spring.flyway.user", postgres::getUsername);
        registry.add("spring.flyway.password", postgres::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired PaymentFinanceService finance;
    @Autowired PaymentWebhookService webhooks;
    @Autowired PaymentAuthorizationRepository authorizations;

    @Test
    void concurrentDeliveriesOfTheSameEventMoveTheLedgerOnce() throws Exception {
        UUID registrationId = authorize(new BigDecimal("5000.00"));
        String eventId = "evt-" + UUID.randomUUID();
        String payload = body(eventId, orderCode(registrationId), "5000.00", WebhookVerification.PAID);

        fireConcurrently(10, () -> webhooks.handle("TESTGW", payload, Map.of()));

        assertThat(count("select count(*) from webhook_events where provider='TESTGW' and provider_event_id=?", eventId))
                .isEqualTo(1);
        assertThat(captureEntries(registrationId)).isEqualTo(1);
        assertThat(count("select count(*) from payment_outbox where event_type='payment.succeeded' and aggregate_id=?",
                registrationId)).isEqualTo(1);
        assertThat(column("select status from payment_authorizations where registration_id=?", registrationId))
                .isEqualTo("SUCCEEDED");
    }

    @Test
    void acknowledgesASignedUrlProbeWithoutRecordingIt() {
        long before = count("select count(*) from webhook_events");

        webhooks.handle("TESTGW", "{\"signature\":\"ping\"}", Map.of());

        assertThat(count("select count(*) from webhook_events")).isEqualTo(before);
    }

    @Test
    void acknowledgesAStaleDeliveryButLeavesAnAuditRow() {
        long before = count("select count(*) from webhook_events");

        webhooks.handle("TESTGW", "{\"signature\":\"stale\"}", Map.of());

        assertThat(count("select count(*) from webhook_events")).isEqualTo(before + 1);
        assertThat(column("select outcome from webhook_events where provider_event_id=?", "stale-event"))
                .isEqualTo("STALE");
    }

    @Test
    void aFailedWebhookClosesTheAuthorizationAndEmitsPaymentFailed() {
        UUID registrationId = authorize(new BigDecimal("2500.00"));
        String eventId = "evt-" + UUID.randomUUID();

        webhooks.handle("TESTGW", body(eventId, orderCode(registrationId), "2500.00",
                WebhookVerification.FAILED), Map.of());

        assertThat(column("select status from payment_authorizations where registration_id=?", registrationId))
                .isEqualTo("FAILED");
        assertThat(column("select outcome from webhook_events where provider_event_id=?", eventId))
                .isEqualTo("FAILED");
        assertThat(count("select count(*) from payment_outbox where event_type='payment.failed' "
                + "and aggregate_id=?", registrationId)).isEqualTo(1);
        assertThat(captureEntries(registrationId)).isZero();
    }

    @Test
    void replayingTheSamePayloadTenTimesIsANoOp() {
        UUID registrationId = authorize(new BigDecimal("2500.00"));
        String eventId = "evt-" + UUID.randomUUID();
        String payload = body(eventId, orderCode(registrationId), "2500.00", WebhookVerification.PAID);

        for (int i = 0; i < 10; i++) webhooks.handle("TESTGW", payload, Map.of());

        assertThat(count("select count(*) from webhook_events where provider_event_id=?", eventId)).isEqualTo(1);
        assertThat(captureEntries(registrationId)).isEqualTo(1);
    }

    @Test
    void anAmountThatDoesNotMatchIsRecordedButNeverPosted() {
        UUID registrationId = authorize(new BigDecimal("5000.00"));
        String eventId = "evt-" + UUID.randomUUID();

        // The signature is good, so this is a real message from the gateway quoting a different number.
        webhooks.handle("TESTGW", body(eventId, orderCode(registrationId), "1.00", WebhookVerification.PAID), Map.of());

        assertThat(column("select outcome from webhook_events where provider_event_id=?", eventId))
                .isEqualTo("AMOUNT_MISMATCH");
        assertThat(captureEntries(registrationId)).isZero();
        assertThat(column("select status from transactions where registration_id=?", registrationId))
                .isEqualTo("PENDING");
        // The row leaves PENDING so the reconciliation job stops asking the gateway the same question:
        // a mismatch is not something a retry can fix, only a person can.
        assertThat(column("select status from payment_authorizations where registration_id=?", registrationId))
                .isEqualTo("AMOUNT_MISMATCH");
    }

    /**
     * An authorisation can exist without its transaction row (older rows had no user, and transactions
     * require one). A paid webhook for it cannot post anything, so the only safe answer is 2xx plus a
     * terminal NEEDS_REVIEW: retrying forever cannot create the missing row, and a person can.
     */
    @Test
    void anAuthorizationWithoutATransactionIsFlaggedForReviewInsteadOfLooping() {
        UUID registrationId = UUID.randomUUID();
        String orderCode = orderCode(registrationId);
        authorizations.upsert(UUID.randomUUID(), registrationId, null, null, new BigDecimal("2500.00"),
                "TESTGW", "PENDING", "https://stub.test/" + registrationId, "stub gateway", orderCode);
        String eventId = "evt-" + UUID.randomUUID();

        webhooks.handle("TESTGW", body(eventId, orderCode, "2500.00", WebhookVerification.PAID), Map.of());

        assertThat(column("select status from payment_authorizations where registration_id=?", registrationId))
                .isEqualTo("NEEDS_REVIEW");
        assertThat(column("select outcome from webhook_events where provider_event_id=?", eventId))
                .isEqualTo("NEEDS_REVIEW");
        assertThat(count("select count(*) from transactions where registration_id=?", registrationId)).isZero();
        assertThat(count("select count(*) from payment_outbox where aggregate_id=?", registrationId)).isZero();
    }

    @Test
    void aReferenceNobodyAuthorisedIsRefusedAndLeavesNoReceipt() {
        String eventId = "evt-" + UUID.randomUUID();

        assertThatThrownBy(() -> webhooks.handle("TESTGW",
                body(eventId, "ORDER-" + UUID.randomUUID(), "5000.00", WebhookVerification.PAID), Map.of()))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        // Refused loudly on purpose: the transaction rolls back, the gateway retries, and the delivery
        // becomes recoverable the moment the mapping is fixed -- rather than being swallowed as accepted.
        assertThat(count("select count(*) from webhook_events where provider_event_id=?", eventId)).isZero();
    }

    @Test
    void anUnknownProviderWritesNothingAtAll() {
        String eventId = "evt-" + UUID.randomUUID();

        assertThatThrownBy(() -> webhooks.handle("NOPE",
                body(eventId, "ORDER-whatever", "5000.00", WebhookVerification.PAID), Map.of()))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(count("select count(*) from webhook_events where provider_event_id=?", eventId)).isZero();
    }

    private UUID authorize(BigDecimal amount) {
        UUID registrationId = UUID.randomUUID();
        finance.authorize(registrationId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), amount,
                "Ticket", "TESTGW");
        return registrationId;
    }

    private int captureEntries(UUID registrationId) {
        return count("select count(*) from journal_entries where entry_type='CAPTURE' and reference_id=?", registrationId);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private String column(String sql, Object... args) {
        return jdbc.queryForObject(sql, String.class, args);
    }

    private static String orderCode(UUID registrationId) {
        return "ORDER-" + registrationId;
    }

    private static String body(String eventId, String orderCode, String amount, String status) {
        return "{\"signature\":\"good\",\"eventId\":\"" + eventId + "\",\"orderCode\":\"" + orderCode
                + "\",\"amount\":" + amount + ",\"status\":\"" + status + "\"}";
    }

    private static void fireConcurrently(int threads, Runnable delivery) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    delivery.run();
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) future.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * A gateway that verifies with a magic word instead of a signature: what is under test here is the
     * service behind the port, and a real signature would make every test depend on PayOS's signer.
     */
    @TestConfiguration
    static class StubGatewayConfiguration {
        @Bean
        PaymentProvider stubGateway() {
            return new StubGateway();
        }
    }

    static final class StubGateway implements PaymentProvider {
        private static final ObjectMapper JSON = new ObjectMapper();

        @Override
        public com.prestigeplanner.payment.provider.PaymentAuthorization authorize(
                UUID registrationId, UUID userId, UUID eventId, UUID organizerId, BigDecimal amount, String description) {
            return new com.prestigeplanner.payment.provider.PaymentAuthorization(
                    orderCode(registrationId), "PENDING", "https://stub.test/" + registrationId, "stub gateway");
        }

        @Override
        public String prepareOrderCode(UUID registrationId, String abandonedOrderCode) {
            return orderCode(registrationId);
        }

        @Override
        public WebhookVerification verifyWebhook(String rawBody, Map<String, String> headers) {
            try {
                Map<String, Object> body = JSON.readValue(rawBody, new TypeReference<Map<String, Object>>() { });
                if ("ping".equals(body.get("signature")))
                    return WebhookVerification.acknowledged();
                if ("stale".equals(body.get("signature")))
                    return WebhookVerification.acknowledged(WebhookVerification.STALE, "stale-event",
                            "ORDER-stale", new BigDecimal("5000"));
                if (!"good".equals(body.get("signature")))
                    return WebhookVerification.invalid("stub: signature missing");
                Object amount = body.get("amount");
                return WebhookVerification.valid((String) body.get("eventId"), (String) body.get("orderCode"),
                        amount == null ? null : new BigDecimal(amount.toString()),
                        (String) body.getOrDefault("status", WebhookVerification.PAID));
            } catch (Exception e) {
                return WebhookVerification.invalid("stub: " + e);
            }
        }

        /** This stub holds no links, so the reconciliation job has nothing to ask it about. */
        @Override
        public java.util.Optional<com.prestigeplanner.payment.provider.PaymentProvider.Snapshot> inspect(String providerOrderCode) {
            return java.util.Optional.empty();
        }

        @Override
        public String providerName() {
            return "TESTGW";
        }
    }
}
