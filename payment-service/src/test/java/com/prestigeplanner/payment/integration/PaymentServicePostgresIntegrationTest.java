package com.prestigeplanner.payment.integration;

import com.prestigeplanner.payment.PaymentServiceApplication;
import com.prestigeplanner.payment.dto.request.CreateWithdrawalRequest;
import com.prestigeplanner.payment.service.PaymentFinanceService;
import com.prestigeplanner.payment.outbox.PaymentOutboxClaimService;
import com.prestigeplanner.payment.repository.PaymentOutboxRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(classes = PaymentServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate",
                "prestigeplanner.payment.persistence-enabled=true",
                "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.security.oauth2.resource.servlet.JwtDecoderProviderConfiguration"})
class PaymentServicePostgresIntegrationTest {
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
    @Autowired PaymentOutboxRepository outbox;
    @Autowired PaymentOutboxClaimService outboxClaims;

    @Test
    void flywayCreatesOnlyPaymentOwnedSchemaWithoutForeignKeys() {
        assertThat(jdbc.queryForObject("select count(*) from payment_flyway_schema_history where success=true", Integer.class))
                .isEqualTo(4);
        assertThat(jdbc.queryForObject("select count(*) from information_schema.table_constraints where table_schema='public' and constraint_type='FOREIGN KEY'", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_schema='public' and table_name in ('transactions','withdrawal_requests','organizer_finance_balances','payment_settings')", Integer.class))
                .isEqualTo(4);
        assertThat(jdbc.queryForObject("select count(*) from information_schema.columns where table_name='payment_outbox' and column_name in ('claimed_at','claimed_by','next_attempt_at')", Integer.class))
                .isEqualTo(3);
        assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_schema='public' and table_name='payment_outbox'", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void authorizeCaptureAndWithdrawalKeepProjectionConsistent() {
        UUID organizer = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        UUID event = UUID.randomUUID();
        UUID registration = UUID.randomUUID();
        jdbc.update("insert into organizer_finance_balances(organizer_id,total_revenue,available_balance) values(?,?,?)",
                organizer, new BigDecimal("5000.00"), new BigDecimal("5000.00"));

        var authorization = finance.authorize(registration, user, event, organizer, new BigDecimal("1250.00"), "Ticket purchase", "MOCK");
        assertThat(authorization.getStatus()).isEqualTo("PENDING");
        finance.capture(registration);

        assertThat(jdbc.queryForObject("select status from transactions where registration_id=?", String.class, registration))
                .isEqualTo("SUCCESS");
        assertThat(jdbc.queryForObject("select total_revenue from organizer_finance_balances where organizer_id=?", BigDecimal.class, organizer))
                .isEqualByComparingTo("6250.00");

        var withdrawal = finance.createWithdrawal(organizer, CreateWithdrawalRequest.builder()
                .amount(new BigDecimal("1000.00")).bankName("Bank").bankAccount("123").accountOwner("Owner").build());
        assertThat(withdrawal.getStatus()).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("select available_balance from organizer_finance_balances where organizer_id=?", BigDecimal.class, organizer))
                .isEqualByComparingTo("5250.00");
    }

    @Test
    void repeatedAuthorizationAndCaptureRemainIdempotent() {
        UUID organizer = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        UUID event = UUID.randomUUID();
        UUID registration = UUID.randomUUID();
        jdbc.update("insert into organizer_finance_balances(organizer_id,total_revenue,available_balance) values(?,?,?)",
                organizer, new BigDecimal("0.00"), new BigDecimal("0.00"));

        finance.authorize(registration, user, event, organizer, new BigDecimal("700.00"), "Ticket", "MOCK");
        finance.authorize(registration, user, event, organizer, new BigDecimal("700.00"), "Ticket", "MOCK");
        finance.capture(registration);
        finance.capture(registration);

        assertThat(jdbc.queryForObject("select count(*) from payment_authorizations where registration_id=?", Integer.class, registration))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from transactions where registration_id=?", Integer.class, registration))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select total_revenue from organizer_finance_balances where organizer_id=?", BigDecimal.class, organizer))
                .isEqualByComparingTo("700.00");
    }

    @Test
    void insufficientWithdrawalDoesNotMutateProjection() {
        UUID organizer = UUID.randomUUID();
        jdbc.update("insert into organizer_finance_balances(organizer_id,total_revenue,available_balance) values(?,?,?)",
                organizer, new BigDecimal("100.00"), new BigDecimal("100.00"));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> finance.createWithdrawal(organizer,
                        CreateWithdrawalRequest.builder().amount(new BigDecimal("101.00")).bankName("Bank")
                                .bankAccount("123").accountOwner("Owner").build()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.queryForObject("select available_balance from organizer_finance_balances where organizer_id=?", BigDecimal.class, organizer))
                .isEqualByComparingTo("100.00");
    }

    @Test
    void outboxClaimRetryStaleClaimAndConcurrentClaimAreSafe() {
        UUID eventId = UUID.randomUUID();
        UUID aggregateId = UUID.randomUUID();
        outbox.append(eventId, "payment.test", aggregateId, "{\"eventId\":\"test\"}");

        var first = outboxClaims.claim();
        assertThat(first.events()).hasSize(1);
        assertThat(outboxClaims.claim().events()).isEmpty();

        outbox.markFailed(eventId, first.claimId(), "broker unavailable", Instant.now());
        assertThat(jdbc.queryForObject("select attempts from payment_outbox where event_id=?", Integer.class, eventId))
                .isEqualTo(1);

        var second = outboxClaims.claim();
        assertThat(second.events()).hasSize(1);
        jdbc.update("update payment_outbox set claimed_at=now() - interval '6 minutes' where event_id=?", eventId);
        var stale = outboxClaims.claim();
        assertThat(stale.events()).hasSize(1);
        outbox.markPublished(eventId, stale.claimId());
        assertThat(jdbc.queryForObject("select published_at is not null from payment_outbox where event_id=?", Boolean.class, eventId))
                .isTrue();
    }
}
