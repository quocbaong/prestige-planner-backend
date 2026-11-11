package com.prestigeplanner.payment.unit;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentJpaPersistenceContractTest {
    @Test
    void paymentPersistenceUsesJpaAndKeepsNativeSqlInRepositories() throws Exception {
        Path main = Path.of("src/main/java/com/prestigeplanner/payment");
        String[] entities = {"PaymentTransaction", "PaymentAuthorization", "Withdrawal",
                "OrganizerFinanceBalance", "PaymentSetting", "PaymentOutboxEvent", "WebhookEvent"};
        for (String entity : entities) {
            String source = Files.readString(main.resolve("entity/" + entity + ".java"));
            assertThat(source).contains("@Entity", "@Table");
        }
        Path repository = main.resolve("repository");
        for (String name : new String[]{"PaymentTransactionRepository", "PaymentAuthorizationRepository",
                "WithdrawalRepository", "OrganizerFinanceBalanceRepository", "PaymentSettingsRepository",
                "PaymentOutboxRepository", "PaymentWebhookRepository"}) {
            String source = Files.readString(repository.resolve(name + ".java"));
            assertThat(source).contains("JpaRepository");
            assertThat(source).doesNotContain("JdbcTemplate", "NamedParameterJdbcTemplate", "EntityManager");
        }
        String publisher = Files.readString(main.resolve("kafka/producer/PaymentOutboxPublisher.java"));
        assertThat(publisher).doesNotContain("JdbcTemplate", "NamedParameterJdbcTemplate", "EntityManager")
                .contains("PaymentOutboxClaimService", "markPublished", "markFailed");
    }

    @Test
    void outboxClaimIsPostgresSafeAndSchemaIsForwardOnly() throws Exception {
        Path main = Path.of("src/main/java/com/prestigeplanner/payment");
        String repository = Files.readString(main.resolve("repository/PaymentOutboxRepository.java"));
        assertThat(repository).contains("FOR UPDATE SKIP LOCKED", "claimed_by", "next_attempt_at", "last_error");
        assertThat(Files.readString(Path.of("src/main/resources/db/migration/V4__payment_outbox_claims.sql")))
                .contains("ADD COLUMN IF NOT EXISTS claimed_at", "CREATE INDEX IF NOT EXISTS");
    }
}
