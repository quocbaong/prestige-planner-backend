package com.prestigeplanner.payment.unit;

import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.assertj.core.api.Assertions.assertThat;

class PaymentBoundaryContractTest {
    @Test
    void paymentSchemaHasNoCrossDomainForeignKeysOrDatabaseReferences() throws Exception {
        String schema = Files.readString(Path.of("src/main/resources/db/migration/V1__payment_schema.sql"));
        String migrations = Files.readString(Path.of("src/main/resources/db/migration/V2__payment_settings_ownership.sql"));
        assertThat(schema.toLowerCase()).doesNotContain("foreign key", "order_db", "ticket_db", "user_db");
        assertThat(migrations).contains("api.stripeActive", "security.twoFactorEnabled", "branding.logoUrl");
        assertThat(schema).contains("payment_authorizations", "transactions", "withdrawal_requests", "organizer_finance_balances");
        String openApi = Files.readString(Path.of("../contracts/openapi/payment-service.yaml"));
        assertThat(openApi).contains("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/pdf");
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
