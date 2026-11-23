package com.prestigeplanner.payment.integration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import java.sql.Connection;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
class V16BookingPaymentsPostgresIntegrationTest {
    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void upgradesExistingTicketRowsAndReplaysWithoutAddingForeignKeys() throws Exception {
        var source = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        var jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).target("15").load().migrate();
        UUID registration = UUID.randomUUID();
        jdbc.update("INSERT INTO payment_authorizations(id,registration_id,amount,provider,status) VALUES (?,?,100,'PAYOS','PENDING')",
                UUID.randomUUID(), registration);
        jdbc.update("INSERT INTO escrow_holds(id,registration_id,organizer_id,amount,status) VALUES (?,?,?,100,'HELD')",
                UUID.randomUUID(), registration, UUID.randomUUID());
        jdbc.update("INSERT INTO withdrawal_requests(id,organizer_id,amount,bank_account,bank_name,account_owner) VALUES (?,?,10,'123','Bank','Owner')",
                UUID.randomUUID(), UUID.randomUUID());
        Integer foreignKeys = jdbc.queryForObject("SELECT count(*) FROM information_schema.table_constraints WHERE table_schema='public' AND constraint_type='FOREIGN KEY'", Integer.class);
        Flyway.configure().dataSource(source).load().migrate();
        try (Connection connection = source.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/migration/V16__vendor_booking_payments.sql"));
        }
        for (String table : new String[]{"payment_authorizations", "escrow_holds"}) {
            assertThat(jdbc.queryForMap("SELECT purpose,payee_type,vendor_id,booking_id,payment_kind FROM " + table + " WHERE registration_id=?", registration))
                    .containsEntry("purpose", "TICKET_ORDER").containsEntry("payee_type", "ORGANIZER")
                    .containsEntry("vendor_id", null).containsEntry("booking_id", null).containsEntry("payment_kind", null);
            for (String invalid : new String[]{"purpose='INVALID'", "payee_type='INVALID'", "payment_kind='INVALID'"}) {
                assertThatThrownBy(() -> jdbc.update("UPDATE " + table + " SET " + invalid))
                        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            }
            jdbc.update("UPDATE " + table + " SET purpose='SERVICE_BOOKING',payee_type='VENDOR',vendor_id=?,booking_id='BKG-2026-001',payment_kind='DEPOSIT'", UUID.randomUUID());
            jdbc.update("UPDATE " + table + " SET payment_kind='SHORTFALL'");
        }
        assertThat(jdbc.queryForObject("SELECT consumed_amount FROM escrow_holds", java.math.BigDecimal.class)).isZero();
        jdbc.update("UPDATE escrow_holds SET fee_amount=10,net_amount=20,consumed_amount=70");
        assertThatThrownBy(() -> jdbc.update("UPDATE escrow_holds SET consumed_amount=71"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE escrow_holds SET consumed_amount=-1"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("SELECT payee_type FROM withdrawal_requests", String.class)).isEqualTo("ORGANIZER");
        assertThat(jdbc.queryForMap("SELECT name,type FROM ledger_accounts WHERE code='VENDOR_PAYABLE'"))
                .containsEntry("name", "Payable to vendors").containsEntry("type", "LIABILITY");
        jdbc.update("INSERT INTO booking_settlements(booking_id,event_id,organizer_id,vendor_id,outcome,deposit_amount,remainder_amount,taken_from_tickets,shortfall_amount,fee_amount,net_amount,shortfall_paid_at,last_reminded_at,settled_at) VALUES ('SB-string-id',?,?,?,'SETTLED',10,20,15,5,3,27,now(),now(),now())",
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        assertThat(jdbc.queryForObject("SELECT created_at IS NOT NULL FROM booking_settlements", Boolean.class)).isTrue();
        jdbc.update("INSERT INTO vendor_finance_balances(vendor_id) VALUES (?)", UUID.randomUUID());
        assertThat(jdbc.queryForObject("SELECT total_revenue + available_balance FROM vendor_finance_balances", java.math.BigDecimal.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM information_schema.table_constraints WHERE table_schema='public' AND constraint_type='FOREIGN KEY'", Integer.class)).isEqualTo(foreignKeys);
    }
}
