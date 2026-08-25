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
        assertThat(schema).contains("payment_authorizations", "transactions", "withdrawal_requests", "organizer_finance_balances", "payment_migration_checkpoints", "payment_reconciliation_manifest");
        String openApi = Files.readString(Path.of("../contracts/openapi/payment-service.yaml"));
        assertThat(openApi).contains("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/pdf");
        String compose = Files.readString(Path.of("../docker-compose.yml"));
        String bootstrap = Files.readString(Path.of("../infrastructure/phase2/postgres/bootstrap-payment-database.sh"));
        assertThat(compose).contains("ports: [\"55433:5432\"]", "payment-db-bootstrap:",
                "payment-db-bootstrap: {condition: service_completed_successfully}");
        assertThat(bootstrap).contains("CREATE DATABASE payment_db OWNER payment_owner",
                "WHERE NOT EXISTS", "ALTER SCHEMA public OWNER TO payment_owner");
        Path repositoryDirectory = Path.of("src/main/java/com/prestigeplanner/payment/repository");
        assertThat(repositoryDirectory.resolve("PaymentFinanceRepository.java")).doesNotExist();
        assertThat(repositoryDirectory.resolve("PaymentAuthorizationRepository.java")).exists();
        assertThat(repositoryDirectory.resolve("PaymentTransactionRepository.java")).exists();
        assertThat(repositoryDirectory.resolve("WithdrawalRepository.java")).exists();
        assertThat(repositoryDirectory.resolve("OrganizerFinanceBalanceRepository.java")).exists();
        assertThat(repositoryDirectory.resolve("PaymentSettingsRepository.java")).exists();
    }
}
