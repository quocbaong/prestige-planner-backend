package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.controller.PaymentFinanceController;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.PostMapping;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentBoundaryContractTest {

    /** Only a verified webhook may settle a payment; no controller route may call capture. */
    @Test
    void noHttpRouteCanSettleAPaymentDirectly() {
        boolean exposesCapture = Arrays.stream(PaymentFinanceController.class.getDeclaredMethods())
                .flatMap(method -> Arrays.stream(method.getAnnotationsByType(PostMapping.class)))
                .flatMap(mapping -> Arrays.stream(mapping.value()))
                .anyMatch(path -> path.contains("capture"));
        assertThat(exposesCapture).isFalse();
    }

    @Test
    void paymentSchemaHasNoCrossDomainForeignKeysOrDatabaseReferences() throws Exception {
        String schema = Files.readString(Path.of("src/main/resources/db/migration/V1__payment_schema.sql"));
        String migrations = Files.readString(Path.of("src/main/resources/db/migration/V2__payment_settings_ownership.sql"));
        assertThat(schema.toLowerCase()).doesNotContain("foreign key", "order_db", "ticket_db", "user_db");
        assertThat(migrations).contains("api.stripeActive", "security.twoFactorEnabled", "branding.logoUrl");
        assertThat(schema).contains("payment_authorizations", "transactions", "withdrawal_requests", "organizer_finance_balances");
        String compose = Files.readString(Path.of("../docker-compose.yml"));
        assertThat(compose).contains("ports: [\"55433:5432\"]", "POSTGRES_DB: payment_db",
                "payment-postgres: {condition: service_healthy}");
        Path repositoryDirectory = Path.of("src/main/java/com/prestigeplanner/payment/repository");
        assertThat(repositoryDirectory.resolve("PaymentFinanceRepository.java")).doesNotExist();
        assertThat(repositoryDirectory.resolve("PaymentAuthorizationRepository.java")).exists();
        assertThat(repositoryDirectory.resolve("PaymentTransactionRepository.java")).exists();
        assertThat(repositoryDirectory.resolve("WithdrawalRepository.java")).exists();
        assertThat(repositoryDirectory.resolve("OrganizerFinanceBalanceRepository.java")).exists();
        assertThat(repositoryDirectory.resolve("PaymentSettingsRepository.java")).exists();
    }
}
