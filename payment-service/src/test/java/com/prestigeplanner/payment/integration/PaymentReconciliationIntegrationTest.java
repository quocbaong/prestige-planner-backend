package com.prestigeplanner.payment.integration;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.payment.PaymentServiceApplication;
import com.prestigeplanner.payment.provider.PaymentProvider;
import com.prestigeplanner.payment.provider.PaymentProvider.Snapshot;
import com.prestigeplanner.payment.provider.WebhookVerification;
import com.prestigeplanner.payment.repository.PaymentAuthorizationRepository;
import com.prestigeplanner.payment.service.PaymentFinanceService;
import com.prestigeplanner.payment.service.PaymentReconciliationJob;
import com.prestigeplanner.payment.service.PaymentSettlementAuditJob;
import com.prestigeplanner.payment.service.PaymentWebhookService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The webhook is retried by the gateway for a while and then abandoned, so a payment whose callback never
 * arrived has to be recoverable from this side. These tests run the real database and the real ledger: the
 * claim being checked is that the reconciliation job and the webhook agree on one settlement, not that a
 * mock was called.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(classes = PaymentServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate",
                "prestigeplanner.payment.persistence-enabled=true",
                "prestigeplanner.payment.payos.client-id=test-client",
                "prestigeplanner.payment.payos.api-key=test-api-key",
                "prestigeplanner.payment.payos.checksum-key=test-checksum-key",
                // The scheduled pass is held back so each test drives reconciliation itself: a background
                // thread settling the same row mid-assertion would make the result a coin toss.
                "prestigeplanner.payment.reconciliation-initial-delay-ms=3600000",
                "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.security.oauth2.resource.servlet.JwtDecoderProviderConfiguration"})
@Import(PaymentReconciliationIntegrationTest.StubGatewayConfiguration.class)
class PaymentReconciliationIntegrationTest {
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
    @Autowired PaymentReconciliationJob reconciliation;
    @Autowired PaymentSettlementAuditJob settlementAudit;
    @Autowired PaymentAuthorizationRepository authorizations;

    @AfterEach
    void forgetWhatTheGatewayWasSaying() {
        StubGateway.state = null;
        StubGateway.paid = null;
        StubGateway.inspections.set(0);
    }

    @Test
    void settlesAPaymentWhoseWebhookNeverArrived() {
        UUID registrationId = authorize(new BigDecimal("5000.00"));
        StubGateway.state = Snapshot.PAID;
        StubGateway.paid = new BigDecimal("5000.00");
        ageTheAuthorization(registrationId);

        reconciliation.reconcileUnsettledPayments();

        System.out.println("DIAG authz=" + jdbc.queryForList(
                "select registration_id,status,provider,provider_order_code,amount,updated_at from payment_authorizations where registration_id=?",
                registrationId));
        System.out.println("DIAG txns=" + jdbc.queryForList(
                "select registration_id,type,status,amount from transactions where registration_id=?", registrationId));
        System.out.println("DIAG events=" + jdbc.queryForList(
                "select provider,provider_event_id,outcome from webhook_events"));
        System.out.println("DIAG journals=" + jdbc.queryForList(
                "select entry_type,reference_id from journal_entries"));

        assertThat(captureEntries(registrationId)).isEqualTo(1);
        assertThat(column("select status from payment_authorizations where registration_id=?", registrationId))
                .isEqualTo("SUCCEEDED");
        assertThat(column("select status from transactions where registration_id=?", registrationId))
                .isEqualTo("SUCCESS");
        assertThat(count("select count(*) from payment_outbox where event_type='payment.succeeded' and aggregate_id=?",
                registrationId)).isEqualTo(1);
        // The receipt carries the gateway's transfer reference, which is what a late webhook will match on.
        assertThat(count("select count(*) from webhook_events where provider_event_id=?", transfer(orderCode(registrationId))))
                .isEqualTo(1);
    }

    /** The webhook that arrives after the job already settled must not post the money a second time. */
    @Test
    void aWebhookArrivingAfterReconciliationIsRecordedButNotPostedTwice() {
        UUID registrationId = authorize(new BigDecimal("5000.00"));
        StubGateway.state = Snapshot.PAID;
        StubGateway.paid = new BigDecimal("5000.00");
        ageTheAuthorization(registrationId);
        reconciliation.reconcileUnsettledPayments();

        webhooks.handle("RECONGW", body(transfer(orderCode(registrationId)), orderCode(registrationId), "5000.00"),
                Map.of());

        assertThat(captureEntries(registrationId)).isEqualTo(1);
        assertThat(count("select count(*) from payment_outbox where event_type='payment.succeeded' and aggregate_id=?",
                registrationId)).isEqualTo(1);
    }

    /** And the other order: a settled payment is not something the job looks at a second time. */
    @Test
    void reconciliationAfterTheWebhookHasNothingLeftToDo() {
        UUID registrationId = authorize(new BigDecimal("5000.00"));
        webhooks.handle("RECONGW", body("evt-" + UUID.randomUUID(), orderCode(registrationId), "5000.00"), Map.of());
        StubGateway.state = Snapshot.PAID;
        StubGateway.paid = new BigDecimal("5000.00");
        ageTheAuthorization(registrationId);

        reconciliation.reconcileUnsettledPayments();

        assertThat(captureEntries(registrationId)).isEqualTo(1);
        assertThat(count("select count(*) from payment_outbox where event_type='payment.succeeded' and aggregate_id=?",
                registrationId)).isEqualTo(1);
        // Nothing was asked of the gateway for this payment: the row is no longer PENDING, so it is not in
        // the job's queue at all.
        assertThat(count("select count(*) from webhook_events where provider_event_id=?", transfer(orderCode(registrationId))))
                .isZero();
    }

    @Test
    void leavesALinkThatIsStillWaitingForThePayerAlone() {
        UUID registrationId = authorize(new BigDecimal("5000.00"));
        StubGateway.state = Snapshot.PENDING;
        ageTheAuthorization(registrationId);

        reconciliation.reconcileUnsettledPayments();

        assertThat(captureEntries(registrationId)).isZero();
        assertThat(column("select status from payment_authorizations where registration_id=?", registrationId))
                .isEqualTo("PENDING");
    }

    @Test
    void closesALinkThatExpiredWithoutClosingTheOrder() {
        UUID registrationId = authorize(new BigDecimal("5000.00"));
        StubGateway.state = Snapshot.EXPIRED;
        ageTheAuthorization(registrationId);

        reconciliation.reconcileUnsettledPayments();

        assertThat(captureEntries(registrationId)).isZero();
        assertThat(column("select status from payment_authorizations where registration_id=?", registrationId))
                .isEqualTo("EXPIRED");
    }

    /**
     * A payment that arrived for a different amount is recorded once, marked so nobody asks again, and
     * never posted. The second pass is aged deliberately: only the status can keep it out of the queue.
     */
    @Test
    void aMismatchedAmountIsMarkedAndNeverAskedAgain() {
        UUID registrationId = authorize(new BigDecimal("5000.00"));
        StubGateway.state = Snapshot.PAID;
        StubGateway.paid = new BigDecimal("1.00");
        ageTheAuthorization(registrationId);

        reconciliation.reconcileUnsettledPayments();

        assertThat(captureEntries(registrationId)).isZero();
        assertThat(column("select status from payment_authorizations where registration_id=?", registrationId))
                .isEqualTo("AMOUNT_MISMATCH");
        assertThat(column("select outcome from webhook_events where provider_event_id=?",
                transfer(orderCode(registrationId)))).isEqualTo("AMOUNT_MISMATCH");

        int asked = StubGateway.inspections.get();
        ageTheAuthorization(registrationId);
        reconciliation.reconcileUnsettledPayments();
        assertThat(StubGateway.inspections.get()).isEqualTo(asked);
        assertThat(captureEntries(registrationId)).isZero();
    }

    /**
     * An authorisation with no transaction row is not something a retry can settle, because
     * transactions.user_id is NOT NULL and the row may predate that rule. The gateway can still say it
     * was paid, so the job has to mark the row terminal instead of asking the same question forever.
     */
    @Test
    void anAuthorizationWithoutATransactionIsFlaggedAndNeverScannedAgain() {
        UUID registrationId = UUID.randomUUID();
        String orderCode = orderCode(registrationId);
        authorizations.upsert(UUID.randomUUID(), registrationId, null, null, new BigDecimal("5000.00"),
                "RECONGW", "PENDING", "https://stub.test/" + registrationId, "stub gateway", orderCode);
        StubGateway.state = Snapshot.PAID;
        StubGateway.paid = new BigDecimal("5000.00");
        ageTheAuthorization(registrationId);

        reconciliation.reconcileUnsettledPayments();

        assertThat(column("select status from payment_authorizations where registration_id=?", registrationId))
                .isEqualTo("NEEDS_REVIEW");
        assertThat(column("select outcome from webhook_events where provider_event_id=?",
                transfer(orderCode))).isEqualTo("NEEDS_REVIEW");
        assertThat(captureEntries(registrationId)).isZero();
        assertThat(count("select count(*) from payment_outbox where aggregate_id=?", registrationId)).isZero();

        int asked = StubGateway.inspections.get();
        ageTheAuthorization(registrationId);
        reconciliation.reconcileUnsettledPayments();
        assertThat(StubGateway.inspections.get()).isEqualTo(asked);
        assertThat(captureEntries(registrationId)).isZero();
    }

    /**
     * The same loop in the other order: the webhook is the one that saw the mismatch. It has to leave the
     * row terminal itself, or reconciliation picks the same unanswerable question up again.
     */
    @Test
    void aMismatchedWebhookLeavesNothingForTheJobToRetry() {
        UUID registrationId = authorize(new BigDecimal("5000.00"));
        webhooks.handle("RECONGW",
                body("evt-" + UUID.randomUUID(), orderCode(registrationId), "1.00"), Map.of());

        assertThat(captureEntries(registrationId)).isZero();
        assertThat(column("select status from payment_authorizations where registration_id=?", registrationId))
                .isEqualTo("AMOUNT_MISMATCH");

        StubGateway.state = Snapshot.PAID;
        StubGateway.paid = new BigDecimal("1.00");
        ageTheAuthorization(registrationId);
        int asked = StubGateway.inspections.get();
        reconciliation.reconcileUnsettledPayments();
        assertThat(StubGateway.inspections.get()).isEqualTo(asked);
        assertThat(captureEntries(registrationId)).isZero();
    }

    /**
     * If the local status was left PENDING after the ledger already moved (a lost status write, a row
     * repaired by hand), the job must repair the row instead of posting the same money twice.
     */
    @Test
    void aRowLeftPendingAfterTheMoneyWasPostedIsRepairedNotPostedAgain() {
        UUID registrationId = authorize(new BigDecimal("5000.00"));
        webhooks.handle("RECONGW",
                body("evt-" + UUID.randomUUID(), orderCode(registrationId), "5000.00"), Map.of());
        jdbc.update("update payment_authorizations set status='PENDING' where registration_id=?", registrationId);
        StubGateway.state = Snapshot.PAID;
        StubGateway.paid = new BigDecimal("5000.00");
        ageTheAuthorization(registrationId);

        reconciliation.reconcileUnsettledPayments();

        assertThat(captureEntries(registrationId)).isEqualTo(1);
        assertThat(column("select status from payment_authorizations where registration_id=?", registrationId))
                .isEqualTo("SUCCEEDED");
        assertThat(count("select count(*) from payment_outbox where event_type='payment.succeeded' and aggregate_id=?",
                registrationId)).isEqualTo(1);
    }

    /**
     * The exact race 3.5 could not close: the local row is already CANCELLED, but PayOS has the money
     * and the webhook never arrived. The terminal recheck must settle it; order-service will turn the
     * resulting payment.succeeded into a refund work item.
     */
    @Test
    void settlesATerminalRowWhenTheGatewaySaysTheMoneyArrived() {
        UUID registrationId = authorize(new BigDecimal("5000.00"));
        makeTerminalDue(registrationId, "CANCELLED");
        StubGateway.state = Snapshot.PAID;
        StubGateway.paid = new BigDecimal("5000.00");

        reconciliation.reconcileUnsettledPayments();

        assertThat(captureEntries(registrationId)).isEqualTo(1);
        assertThat(column("select status from payment_authorizations where registration_id=?", registrationId))
                .isEqualTo("SUCCEEDED");
        assertThat(count("select count(*) from payment_outbox where event_type='payment.succeeded' and aggregate_id=?",
                registrationId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select reconciled_at is not null from payment_authorizations where registration_id=?",
                Boolean.class, registrationId)).isTrue();
    }

    /**
     * A terminal row the gateway still calls unpaid gets one definitive check and then leaves the
     * queue. It must not be re-asked on every scheduler tick.
     */
    @Test
    void aTerminalRowWithNoMoneyIsCheckedOnceAndThenLeftAlone() {
        UUID registrationId = authorize(new BigDecimal("5000.00"));
        makeTerminalDue(registrationId, "CANCELLED");
        StubGateway.state = Snapshot.CANCELLED;

        reconciliation.reconcileUnsettledPayments();

        assertThat(captureEntries(registrationId)).isZero();
        assertThat(column("select status from payment_authorizations where registration_id=?", registrationId))
                .isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject(
                "select reconciled_at is not null from payment_authorizations where registration_id=?",
                Boolean.class, registrationId)).isTrue();

        int asked = StubGateway.inspections.get();
        reconciliation.reconcileUnsettledPayments();
        assertThat(StubGateway.inspections.get()).isEqualTo(asked);
    }

    /**
     * Money arrived after cancellation, but not in the authorised amount. No ledger entry may be
     * posted; the refund signal is the durable outcome.
     */
    @Test
    void aTerminalMismatchEmitsARefundRequiredEvent() {
        UUID registrationId = authorize(new BigDecimal("5000.00"));
        makeTerminalDue(registrationId, "CANCELLED");
        StubGateway.state = Snapshot.PAID;
        StubGateway.paid = new BigDecimal("1.00");

        reconciliation.reconcileUnsettledPayments();

        assertThat(captureEntries(registrationId)).isZero();
        assertThat(column("select status from payment_authorizations where registration_id=?", registrationId))
                .isEqualTo("AMOUNT_MISMATCH");
        assertThat(count("select count(*) from payment_outbox where event_type='payment.refund-required' "
                + "and aggregate_id=?", registrationId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select reconciled_at is not null from payment_authorizations where registration_id=?",
                Boolean.class, registrationId)).isTrue();
    }

    /** The daily audit is independent of the normal retry marker and can still catch a late payment. */
    @Test
    void theDailyAuditFindsMoneyOnAnAlreadyCheckedTerminalRow() {
        UUID registrationId = authorize(new BigDecimal("5000.00"));
        makeTerminalDue(registrationId, "CANCELLED");
        jdbc.update("update payment_authorizations set reconciled_at=now() where registration_id=?", registrationId);
        StubGateway.state = Snapshot.PAID;
        StubGateway.paid = new BigDecimal("5000.00");

        settlementAudit.auditRecentSettlements();

        assertThat(captureEntries(registrationId)).isEqualTo(1);
        assertThat(column("select status from payment_authorizations where registration_id=?", registrationId))
                .isEqualTo("SUCCEEDED");
    }

    private void makeTerminalDue(UUID registrationId, String status) {
        jdbc.update("update payment_authorizations set status=?, updated_at=now() - interval '10 minutes', "
                        + "next_reconciliation_at=now() - interval '1 minute', reconciled_at=null "
                        + "where registration_id=?",
                status, registrationId);
    }

    private UUID authorize(BigDecimal amount) {
        UUID registrationId = UUID.randomUUID();
        finance.authorize(registrationId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), amount,
                "Ticket", "RECONGW");
        return registrationId;
    }

    /** The row has to look older than the grace period, or the job correctly leaves it to the webhook. */
    private void ageTheAuthorization(UUID registrationId) {
        jdbc.update("update payment_authorizations set updated_at = now() - interval '10 minutes' "
                + "where registration_id=?", registrationId);
    }

    private int captureEntries(UUID registrationId) {
        return count("select count(*) from journal_entries where entry_type='CAPTURE' and reference_id=?",
                registrationId);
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

    /** The transfer reference this stub gateway reports, one per order code. */
    private static String transfer(String orderCode) {
        return "FT-" + orderCode;
    }

    private static String body(String eventId, String orderCode, String amount) {
        return "{\"signature\":\"good\",\"eventId\":\"" + eventId + "\",\"orderCode\":\"" + orderCode
                + "\",\"amount\":" + amount + ",\"status\":\"PAID\"}";
    }

    @TestConfiguration
    static class StubGatewayConfiguration {
        @Bean
        PaymentProvider stubGateway() {
            return new StubGateway();
        }
    }

    /**
     * A gateway whose answer the test controls: {@code inspect} is what reconciliation asks, and it is set
     * per test so that one payment can be paid, another still pending.
     */
    static final class StubGateway implements PaymentProvider {
        private static final ObjectMapper JSON = new ObjectMapper();
        static volatile String state;
        static volatile BigDecimal paid;
        static final java.util.concurrent.atomic.AtomicInteger inspections =
                new java.util.concurrent.atomic.AtomicInteger();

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

        @Override
        public Optional<Snapshot> inspect(String providerOrderCode) {
            // The reference is derived from the order code rather than held in a field: every row the job
            // asks about has to come back with its own transfer, exactly as the real gateway would.
            inspections.incrementAndGet();
            return state == null ? Optional.empty()
                    : Optional.of(new Snapshot(state, paid, transfer(providerOrderCode)));
        }

        @Override
        public String providerName() {
            return "RECONGW";
        }
    }
}
