package com.prestigeplanner.payment.integration;

import com.prestigeplanner.payment.PaymentServiceApplication;
import com.prestigeplanner.payment.service.PaymentFinanceService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

@EnabledIfSystemProperty(named = "postgres.integration", matches = "true")
@SpringBootTest(classes = PaymentServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate",
        "prestigeplanner.payment.persistence-enabled=true",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.security.oauth2.resource.servlet.JwtDecoderProviderConfiguration",
        "spring.datasource.url=${payment.url}", "spring.datasource.username=${payment.username}",
        "spring.datasource.password=${payment.password}", "spring.flyway.url=${payment.url}",
        "spring.flyway.user=${payment.username}", "spring.flyway.password=${payment.password}"})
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
        finance.authorize(id, user, event, organizer, BigDecimal.TEN, "Ticket", "MOCK");
        finance.capture(id);
        finance.capture(id);
        assertThatThrownBy(() -> finance.authorize(id, user, event, organizer, new BigDecimal("999"), "Duplicate", "MOCK"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("mismatch");
        finance.capture(id);
        assertThat(jdbc.queryForObject("select amount from transactions where registration_id=?", BigDecimal.class, id)).isEqualByComparingTo("10");
        assertThat(jdbc.queryForObject("select total_revenue from organizer_finance_balances where organizer_id=?", BigDecimal.class, organizer)).isEqualByComparingTo("10");
    }

    @Test
    void missingBalanceWithExistingMoneyHistoryIsNotRecreatedAsZero() {
        UUID id = UUID.randomUUID(), user = UUID.randomUUID(), event = UUID.randomUUID(), organizer = UUID.randomUUID();
        finance.authorize(id, user, event, organizer, BigDecimal.TEN, "Ticket", "MOCK");
        finance.capture(id);
        jdbc.update("delete from organizer_finance_balances where organizer_id=?", organizer);
        assertThatThrownBy(() -> finance.authorize(UUID.randomUUID(), user, event, organizer, BigDecimal.TEN, "Next ticket", "MOCK"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("reconciliation");
        assertThat(jdbc.queryForObject("select count(*) from organizer_finance_balances where organizer_id=?", Integer.class, organizer)).isZero();
    }
}
