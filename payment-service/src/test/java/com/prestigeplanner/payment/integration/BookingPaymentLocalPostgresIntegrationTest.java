package com.prestigeplanner.payment.integration;

import com.prestigeplanner.payment.PaymentServiceApplication;
import com.prestigeplanner.payment.provider.PaymentAuthorization;
import com.prestigeplanner.payment.provider.PaymentProvider;
import com.prestigeplanner.payment.provider.WebhookVerification;
import com.prestigeplanner.payment.service.PaymentFinanceService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

@EnabledIfSystemProperty(named = "postgres.integration", matches = "true")
@SpringBootTest(classes = PaymentServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate",
        "prestigeplanner.payment.persistence-enabled=true",
        "prestigeplanner.payment.payos.client-id=test-client",
        "prestigeplanner.payment.payos.api-key=test-api-key",
        "prestigeplanner.payment.payos.checksum-key=test-checksum-key",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.security.oauth2.resource.servlet.JwtDecoderProviderConfiguration",
        "spring.datasource.url=${payment.url}", "spring.datasource.username=${payment.username}",
        "spring.datasource.password=${payment.password}", "spring.flyway.url=${payment.url}",
        "spring.flyway.user=${payment.username}", "spring.flyway.password=${payment.password}"})
@Import(BookingPaymentLocalPostgresIntegrationTest.StubGatewayConfiguration.class)
class BookingPaymentLocalPostgresIntegrationTest {
    @Autowired PaymentFinanceService finance;
    @Autowired JdbcTemplate jdbc;

    @Test
    void captureRequiresAuthorization() {
        assertThatThrownBy(() -> finance.capture(UUID.randomUUID()))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("not been authorized");
    }

    @Test
    void duplicateCaptureAndAuthorizationCannotChangeSettledRevenue() {
        UUID id = UUID.randomUUID(), user = UUID.randomUUID(), event = UUID.randomUUID(), organizer = UUID.randomUUID();
        finance.authorize(id, user, event, organizer, BigDecimal.TEN, "Ticket", "TESTGW");
        finance.capture(id);
        finance.capture(id);
        assertThatThrownBy(() -> finance.authorize(id, user, event, organizer, new BigDecimal("999"), "Duplicate", "TESTGW"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("mismatch");
        finance.capture(id);
        assertThat(jdbc.queryForObject("select amount from transactions where registration_id=?", BigDecimal.class, id)).isEqualByComparingTo("10");
        assertThat(jdbc.queryForObject("select total_revenue from organizer_finance_balances where organizer_id=?", BigDecimal.class, organizer)).isEqualByComparingTo("10");
    }

    @Test
    void missingBalanceWithExistingMoneyHistoryIsNotRecreatedAsZero() {
        UUID id = UUID.randomUUID(), user = UUID.randomUUID(), event = UUID.randomUUID(), organizer = UUID.randomUUID();
        finance.authorize(id, user, event, organizer, BigDecimal.TEN, "Ticket", "TESTGW");
        finance.capture(id);
        jdbc.update("delete from organizer_finance_balances where organizer_id=?", organizer);
        assertThatThrownBy(() -> finance.authorize(UUID.randomUUID(), user, event, organizer, BigDecimal.TEN, "Next ticket", "TESTGW"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("reconciliation");
        assertThat(jdbc.queryForObject("select count(*) from organizer_finance_balances where organizer_id=?", Integer.class, organizer)).isZero();
    }

    @TestConfiguration
    static class StubGatewayConfiguration {
        @Bean
        PaymentProvider stubGateway() {
            return new StubGateway();
        }
    }

    static final class StubGateway implements PaymentProvider {
        @Override
        public PaymentAuthorization authorize(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                              BigDecimal amount, String description) {
            return new PaymentAuthorization("ORDER-" + registrationId, "PENDING",
                    "https://stub.test/" + registrationId, "stub gateway");
        }

        @Override
        public String prepareOrderCode(UUID registrationId, String abandonedOrderCode) {
            return "ORDER-" + registrationId;
        }

        @Override
        public WebhookVerification verifyWebhook(String rawBody, Map<String, String> headers) {
            return WebhookVerification.invalid("stub: no webhooks in this test");
        }

        /** Nothing real is behind this stub, so there is no gateway to ask about an unsettled payment. */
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
