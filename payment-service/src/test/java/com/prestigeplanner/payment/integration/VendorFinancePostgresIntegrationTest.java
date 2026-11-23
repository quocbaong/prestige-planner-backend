package com.prestigeplanner.payment.integration;

import com.prestigeplanner.payment.repository.VendorFinanceRepository;
import com.prestigeplanner.payment.service.WithdrawalProofService;
import java.math.BigDecimal;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.assertj.core.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class VendorFinancePostgresIntegrationTest {
    @Container static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test void financeRowsAndProofsAreScopedToVendor() {
        var source = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(source).load().migrate();
        var jdbc = new JdbcTemplate(source);
        var finance = new VendorFinanceRepository(jdbc);
        UUID vendor = UUID.randomUUID(), organizer = UUID.randomUUID(), other = UUID.randomUUID();
        UUID deposit = UUID.randomUUID(), shortfall = UUID.randomUUID(), entry = UUID.randomUUID();
        for (UUID registration : new UUID[]{deposit, shortfall}) {
            jdbc.update("INSERT INTO payment_authorizations(id,registration_id,amount,provider,status,purpose,payee_type,vendor_id,booking_id,payment_kind) VALUES (?,?,1000,'PAYOS','SUCCEEDED','SERVICE_BOOKING','VENDOR',?,'BKG-string',?)",
                    UUID.randomUUID(), registration, vendor, registration.equals(deposit) ? "DEPOSIT" : "SHORTFALL");
            jdbc.update("INSERT INTO transactions(id,user_id,organizer_id,registration_id,type,status,amount) VALUES (?,?,?,?,'TICKET_SALE','SUCCESS',1000)",
                    UUID.randomUUID(), organizer, organizer, registration);
        }
        jdbc.update("INSERT INTO booking_settlements(booking_id,vendor_id,taken_from_tickets,settled_at) VALUES ('BKG-string',?,2000,now())", vendor);
        jdbc.update("INSERT INTO journal_entries(id,entry_type,reference_type,reference_id,idempotency_key) VALUES (?,'SETTLEMENT','BOOKING',?,'test-settlement')", entry, UUID.randomUUID());
        jdbc.update("INSERT INTO journal_lines(id,entry_id,account_code,organizer_id,debit,credit) VALUES (?,?,'VENDOR_PAYABLE',?,0,2700)", UUID.randomUUID(),entry,vendor);
        jdbc.update("INSERT INTO journal_lines(id,entry_id,account_code,debit,credit) VALUES (?,?,'PLATFORM_FEE_REVENUE',0,300)", UUID.randomUUID(),entry);
        UUID withdrawal = UUID.randomUUID();
        jdbc.update("INSERT INTO withdrawal_requests(id,organizer_id,payee_type,amount,bank_account,bank_name,account_owner,status) VALUES (?,?,'VENDOR',1000,'123','Bank','Vendor','COMPLETED')",withdrawal,vendor);
        jdbc.update("INSERT INTO transactions(id,user_id,organizer_id,withdrawal_id,type,status,amount) VALUES (?,?,?,?,'WITHDRAWAL','SUCCESS',1000)", UUID.randomUUID(),vendor,vendor,withdrawal);
        jdbc.update("INSERT INTO withdrawal_proofs(withdrawal_id,content_type,content,uploaded_by) VALUES (?,'application/pdf',?,?)",withdrawal,new byte[]{1,2},organizer);
        var rows = finance.transactions(vendor);
        assertThat(rows).extracting(t -> t.getType()).containsExactlyInAnyOrder("DEPOSIT","SHORTFALL","REMAINDER","PLATFORM_FEE","WITHDRAWAL");
        assertThat(finance.transactions(other)).isEmpty();
        assertThat(finance.earnedNet(vendor)).isEqualByComparingTo("2700");
        assertThat(finance.refunds(vendor)).isZero();
        var proofs = new WithdrawalProofService(jdbc);
        assertThat(proofs.get(withdrawal,vendor,"VENDOR").content()).containsExactly(1,2);
        assertThatThrownBy(() -> proofs.get(withdrawal,other,"VENDOR")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> proofs.get(withdrawal,vendor,"ORGANIZER")).isInstanceOf(ResponseStatusException.class);
    }
}
