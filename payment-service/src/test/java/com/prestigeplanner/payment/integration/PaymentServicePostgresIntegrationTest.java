package com.prestigeplanner.payment.integration;

import com.prestigeplanner.payment.PaymentServiceApplication;
import com.prestigeplanner.payment.client.UserDirectoryClient;
import com.prestigeplanner.payment.client.EventDirectoryClient;
import com.prestigeplanner.payment.client.EventDirectoryClient.EventSnapshot;
import com.prestigeplanner.payment.dto.request.CreateWithdrawalRequest;
import com.prestigeplanner.payment.provider.PaymentAuthorization;
import com.prestigeplanner.payment.provider.PaymentProvider;
import com.prestigeplanner.payment.provider.PaymentProvider.Snapshot;
import com.prestigeplanner.payment.provider.WebhookVerification;
import com.prestigeplanner.payment.service.EscrowService;
import com.prestigeplanner.payment.service.PaymentFinanceService;
import com.prestigeplanner.payment.service.WithdrawalProofService;
import com.prestigeplanner.payment.outbox.PaymentOutboxClaimService;
import com.prestigeplanner.payment.repository.PaymentOutboxRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.mock.web.MockMultipartFile;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(classes = PaymentServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate",
                "prestigeplanner.payment.persistence-enabled=true",
                "prestigeplanner.payment.payos.client-id=test-client",
                "prestigeplanner.payment.payos.api-key=test-api-key",
                "prestigeplanner.payment.payos.checksum-key=test-checksum-key",
                "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.security.oauth2.resource.servlet.JwtDecoderProviderConfiguration"})
@Import(PaymentServicePostgresIntegrationTest.StubGatewayConfiguration.class)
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
    @Autowired EscrowService escrow;
    @Autowired PaymentOutboxRepository outbox;
    @Autowired PaymentOutboxClaimService outboxClaims;
    @Autowired WithdrawalProofService proofs;
    @MockBean UserDirectoryClient users;
    @MockBean EventDirectoryClient events;
    @MockBean com.prestigeplanner.payment.client.MarketplaceBookingClient marketplace;
    @Autowired com.prestigeplanner.payment.service.BookingSettlementService bookingSettlements;
    @Autowired com.prestigeplanner.payment.repository.PaymentSettingsRepository paymentSettings;

    /**
     * Processing a payout emails the organizer through user-service. The ledger is what this class tests,
     * so the peer is stubbed instead of started; the real HTTP client has its own test.
     */
    @BeforeEach
    void stubUserDirectory() {
        when(users.email(any())).thenReturn("organizer@example.test");
    }

    private void stubCompletedEvent(UUID event, UUID organizer) {
        Instant end = Instant.now().minusSeconds(3600);
        when(events.get(event)).thenReturn(new EventSnapshot(event, organizer, "Event", "COMPLETED",
                end.minusSeconds(3600), end));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"DEPOSIT", "SHORTFALL"})
    void bookingAuthorizationPersistsItsPayeeAndReusesTheLink(String kind) {
        UUID registration = UUID.randomUUID(), user = UUID.randomUUID(), event = UUID.randomUUID();
        UUID organizer = UUID.randomUUID(), vendor = UUID.randomUUID();
        var context = new com.prestigeplanner.payment.provider.PaymentContext(
                "SERVICE_BOOKING", "VENDOR", vendor, "BKG-2026-001", kind);
        var first = finance.authorize(registration, user, event, organizer, BigDecimal.TEN, "Booking", "TESTGW", context);
        var retry = finance.authorize(registration, user, event, organizer, BigDecimal.TEN, "Booking", "TESTGW", context);
        assertThat(retry.getPaymentId()).isEqualTo(first.getPaymentId());
        assertThat(retry.getPaymentUrl()).isEqualTo(first.getPaymentUrl());
        assertThat(jdbc.queryForMap("SELECT purpose,payee_type,vendor_id,booking_id,payment_kind FROM payment_authorizations WHERE registration_id=?", registration))
                .containsEntry("purpose", "SERVICE_BOOKING").containsEntry("payee_type", "VENDOR")
                .containsEntry("vendor_id", vendor).containsEntry("booking_id", "BKG-2026-001")
                .containsEntry("payment_kind", kind);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM transactions WHERE registration_id=?", Integer.class, registration)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT type FROM transactions WHERE registration_id=?", String.class, registration))
                .isEqualTo("BOOKING_" + kind);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM organizer_finance_balances WHERE organizer_id=?", Integer.class, organizer)).isZero();
    }

    @Autowired com.prestigeplanner.payment.service.PaymentWebhookService bookingWebhooks;
    @Autowired com.prestigeplanner.payment.repository.EscrowHoldRepository holdRepository;
    @Autowired com.prestigeplanner.payment.repository.PaymentTransactionRepository transactionRepository;

    @Test
    void acceptedBookingAndLaterTicketReleasePostTheCompleteExampleOnce() {
        UUID organizer = UUID.randomUUID(), vendor = UUID.randomUUID(), event = UUID.randomUUID();
        UUID deposit = UUID.randomUUID(), ticket = UUID.randomUUID();
        String booking = "SB-" + UUID.randomUUID();
        String previousRate = paymentSettings.findPaymentOwned().get("finance.commissionRate");
        try {
            paymentSettings.saveSetting("finance.commissionRate", "10");
            finance.authorize(ticket, UUID.randomUUID(), event, organizer, new BigDecimal("100"), "Ticket", "TESTGW");
            finance.capture(ticket);
            var context = new com.prestigeplanner.payment.provider.PaymentContext("SERVICE_BOOKING", "VENDOR", vendor, booking, "DEPOSIT");
            finance.authorize(deposit, organizer, event, organizer, BigDecimal.TEN, "Booking", "TESTGW", context);
            bookingWebhooks.settle("TESTGW", "deposit-" + deposit, "ORDER-" + deposit, BigDecimal.TEN, "PAID");
            when(marketplace.eligibility(booking)).thenReturn(new com.prestigeplanner.payment.client.MarketplaceBookingClient.Eligibility(
                    booking, "WORK_ACCEPTED", event, organizer, vendor, new BigDecimal("30"), BigDecimal.TEN, deposit, "SETTLE", null));
            stubCompletedEvent(event, organizer);
            bookingSettlements.settle(booking);
            bookingSettlements.settle(booking);
            assertThat(netCredit(vendor, "VENDOR_PAYABLE")).isEqualByComparingTo("27");
            var release = escrow.releaseEvent(event, UUID.randomUUID(), "Ticket release").get(0);
            assertThat(release.net()).isEqualByComparingTo("70");
            assertThat(release.fee()).isEqualByComparingTo("10");
            assertThat(jdbc.queryForObject("SELECT sum(l.credit) FROM journal_lines l JOIN journal_entries e ON e.id=l.entry_id WHERE l.account_code='PLATFORM_FEE_REVENUE' AND (e.idempotency_key IN (?, ?) OR e.idempotency_key=?)", BigDecimal.class,
                    "escrow-release:" + holdId(ticket), "escrow-release:" + holdId(deposit), "booking-remainder:" + booking)).isEqualByComparingTo("13");
        } finally {
            paymentSettings.saveSetting("finance.commissionRate", previousRate);
        }
    }

    @Test
    void bookingDepositAndShortfallCaptureAreIsolatedFromTicketMoney() {
        var before = finance.adminOverview();
        UUID organizer = UUID.randomUUID(), vendor = UUID.randomUUID(), event = UUID.randomUUID();
        UUID deposit = UUID.randomUUID(), shortfall = UUID.randomUUID(), ticket = UUID.randomUUID();
        String booking = "SB-" + UUID.randomUUID();
        finance.authorize(ticket, UUID.randomUUID(), event, organizer, new BigDecimal("200"), "Ticket", "TESTGW");
        finance.capture(ticket);
        var depositContext = new com.prestigeplanner.payment.provider.PaymentContext("SERVICE_BOOKING", "VENDOR", vendor, booking, "DEPOSIT");
        finance.authorize(deposit, organizer, event, organizer, new BigDecimal("100"), "Booking", "TESTGW", depositContext);
        bookingWebhooks.settle("TESTGW", "deposit-" + deposit, "ORDER-" + deposit, new BigDecimal("100"), "PAID");
        bookingWebhooks.settle("TESTGW", "deposit-replay-" + deposit, "ORDER-" + deposit, new BigDecimal("100"), "PAID");
        assertThat(jdbc.queryForMap("SELECT purpose,payee_type,vendor_id,booking_id,organizer_id FROM escrow_holds WHERE registration_id=?", deposit))
                .containsEntry("purpose", "SERVICE_BOOKING").containsEntry("payee_type", "VENDOR")
                .containsEntry("vendor_id", vendor).containsEntry("booking_id", booking).containsEntry("organizer_id", organizer);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_outbox WHERE aggregate_id=? AND event_type='marketplace.payment.succeeded' AND payload->'payload'->>'kind'='DEPOSIT'", Integer.class, deposit)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_outbox WHERE aggregate_id=? AND event_type='payment.succeeded'", Integer.class, deposit)).isZero();
        assertThat(holdRepository.findHeldIdsByEventId(event)).containsExactly(holdId(ticket));
        assertThat(holdRepository.findEventHolds("HELD", event, org.springframework.data.domain.PageRequest.of(0, 20)).getContent())
                .extracting(com.prestigeplanner.payment.entity.EscrowHold::getRegistrationId).containsExactly(ticket);
        assertThat(holdRepository.summarizeByEvent("HELD", BigDecimal.TEN, org.springframework.data.domain.PageRequest.of(0, 50)).getContent())
                .filteredOn(summary -> event.equals(summary.getEventId())).singleElement().satisfies(summary -> {
                    assertThat(summary.getHoldCount()).isEqualTo(1);
                    assertThat(summary.getAmount()).isEqualByComparingTo("200");
                });
        assertThatThrownBy(() -> escrow.release(holdId(deposit), UUID.randomUUID(), "Release"))
                .isInstanceOf(ResponseStatusException.class);
        jdbc.update("INSERT INTO booking_settlements(booking_id,event_id,organizer_id,vendor_id,shortfall_amount,settled_at) VALUES (?,?,?,?,50,now())", booking, event, organizer, vendor);
        var shortfallContext = new com.prestigeplanner.payment.provider.PaymentContext("SERVICE_BOOKING", "VENDOR", vendor, booking, "SHORTFALL");
        finance.authorize(shortfall, organizer, event, organizer, new BigDecimal("50"), "Shortfall", "TESTGW", shortfallContext);
        bookingWebhooks.settleFromGateway("TESTGW", "shortfall-" + shortfall, "ORDER-" + shortfall, new BigDecimal("50"));
        bookingWebhooks.settleFromGateway("TESTGW", "shortfall-replay-" + shortfall, "ORDER-" + shortfall, new BigDecimal("50"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM journal_entries WHERE idempotency_key=?", Integer.class, "booking-shortfall:" + booking)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT shortfall_paid_at IS NOT NULL FROM booking_settlements WHERE booking_id=?", Boolean.class, booking)).isTrue();
        assertThat(netCredit(vendor, "VENDOR_PAYABLE")).isEqualByComparingTo("42.50");
        assertThat(jdbc.queryForObject("SELECT sum(l.credit) FROM journal_lines l JOIN journal_entries e ON e.id=l.entry_id WHERE e.idempotency_key=? AND l.account_code='PLATFORM_FEE_REVENUE'", BigDecimal.class, "booking-shortfall:" + booking)).isEqualByComparingTo("7.50");
        assertThat(jdbc.queryForObject("SELECT available_balance FROM vendor_finance_balances WHERE vendor_id=?", BigDecimal.class, vendor)).isEqualByComparingTo("42.50");
        assertThat(finance.overview(organizer).getTotalRevenue()).isEqualByComparingTo("200");
        assertThat(finance.overview(organizer).getPlatformFee()).isEqualByComparingTo("0");
        assertThat(transactionRepository.successfulAmount(organizer, "TICKET_SALE")).isEqualByComparingTo("200");
        var after = finance.adminOverview();
        for (var entry : java.util.Map.of("totalRevenue", "200", "bookingDepositTotal", "100",
                "bookingShortfallTotal", "50", "bookingPaymentVolume", "150").entrySet()) {
            var key = entry.getKey();
            assertThat(((BigDecimal) after.get(key)).subtract((BigDecimal) before.get(key)))
                    .as(key).isEqualByComparingTo(entry.getValue());
        }
        assertThat(finance.hasTransaction(deposit)).isTrue();
        assertThat(finance.hasTransaction(shortfall)).isTrue();
        assertThat(finance.capture(shortfall)).isFalse();
        assertThat(finance.transactions(organizer)).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM escrow_holds WHERE registration_id=?", Integer.class, shortfall)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_outbox WHERE aggregate_id=? AND event_type='marketplace.payment.succeeded'", Integer.class, shortfall)).isEqualTo(1);
        stubCompletedEvent(event, organizer);
        assertThatThrownBy(() -> escrow.releaseEvent(event, UUID.randomUUID(), "Ticket release"))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                        assertThat(ex.getReason()).isEqualTo("C\u00f2n \u0111\u01a1n d\u1ecbch v\u1ee5 c\u1ee7a s\u1ef1 ki\u1ec7n ch\u01b0a nghi\u1ec7m thu"));
        for (String status : java.util.List.of("REFUND_PENDING", "REFUNDED", "RELEASED")) {
            jdbc.update("UPDATE escrow_holds SET status=? WHERE registration_id=?", status, deposit);
            assertThat(holdRepository.hasHeldBookingDeposit(event)).isFalse();
        }
        jdbc.update("UPDATE escrow_holds SET status='REFUND_PENDING' WHERE registration_id=?", deposit);
        assertThat(escrow.releaseEvent(event, UUID.randomUUID(), "Ticket release")).hasSize(1);
    }

    @Test
    void flywayCreatesOnlyPaymentOwnedSchemaWithProofForeignKeys() {
        assertThat(jdbc.queryForObject("select count(*) from payment_flyway_schema_history where success=true", Integer.class))
                .isEqualTo(16);
        assertThat(jdbc.queryForObject("select count(*) from information_schema.table_constraints where table_schema='public' and constraint_type='FOREIGN KEY'", Integer.class))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from information_schema.referential_constraints r "
                + "join information_schema.table_constraints f on f.constraint_schema=r.constraint_schema and f.constraint_name=r.constraint_name "
                + "join information_schema.table_constraints p on p.constraint_schema=r.unique_constraint_schema and p.constraint_name=r.unique_constraint_name "
                + "where f.table_schema='public' and ((f.table_name='withdrawal_proofs' and p.table_name='withdrawal_requests') "
                + "or (f.table_name='withdrawal_proof_history' and p.table_name='withdrawal_proofs'))", Integer.class))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_schema='public' and table_name in ('transactions','withdrawal_requests','organizer_finance_balances','payment_settings')", Integer.class))
                .isEqualTo(4);
        assertThat(jdbc.queryForObject("select count(*) from information_schema.columns where table_name='payment_outbox' and column_name in ('claimed_at','claimed_by','next_attempt_at')", Integer.class))
                .isEqualTo(3);
        assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_schema='public' and table_name='payment_outbox'", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_schema='public' and table_name in ('ledger_accounts','journal_entries','journal_lines')", Integer.class))
                .isEqualTo(3);
        assertThat(jdbc.queryForObject("select count(*) from ledger_accounts", Integer.class))
                .isEqualTo(6);
        // V6: the receipt log and the one column that makes a webhook mappable.
        assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_schema='public' and table_name='webhook_events'", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from information_schema.columns where table_name='payment_authorizations' and column_name='provider_order_code'", Integer.class))
                .isEqualTo(1);
        // V9: the durable post-terminal reconciliation state.
        assertThat(jdbc.queryForObject("select count(*) from information_schema.columns where table_name='payment_authorizations' and column_name in ('reconciliation_attempts','next_reconciliation_at','reconciled_at')", Integer.class))
                .isEqualTo(3);
        // V10: one gateway order code cannot belong to two registrations.
        assertThat(jdbc.queryForObject("select count(*) from pg_indexes where tablename='payment_authorizations' and indexname='uq_payment_authorizations_provider_order'", Integer.class))
                .isEqualTo(1);
        // V11: the transfer instructions the platform checkout page renders.
        assertThat(jdbc.queryForObject("select count(*) from information_schema.columns where table_name='payment_authorizations' and column_name in ('qr_code','account_number','account_name','bank_bin','payment_description','payment_expires_at')", Integer.class))
                .isEqualTo(6);
        // V7: the escrow hold and the audit trail of every move it made.
        assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_schema='public' and table_name in ('escrow_holds','escrow_transitions')", Integer.class))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from information_schema.columns where table_name='escrow_holds' and column_name in ('registration_id','organizer_id','amount','fee_amount','net_amount','status','held_at','released_at','updated_at')", Integer.class))
                .isEqualTo(9);
        assertThat(jdbc.queryForObject("select count(*) from information_schema.columns where table_name='escrow_transitions' and column_name in ('hold_id','from_status','to_status','actor_id','reason','journal_entry_id','occurred_at')", Integer.class))
                .isEqualTo(7);
        // V8: the payout's transfer lifecycle -- who picked it up, when, and the bank reference that
        // proves the cash actually left.
        assertThat(jdbc.queryForObject("select count(*) from information_schema.columns where table_name='withdrawal_requests' and column_name in ('processing_by','processing_started_at','transfer_reference','paid_at')", Integer.class))
                .isEqualTo(4);
    }

    @Test
    void authorizeCaptureAndWithdrawalKeepProjectionConsistent() {
        UUID organizer = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        UUID event = UUID.randomUUID();
        UUID registration = UUID.randomUUID();
        stubCompletedEvent(event, organizer);
        jdbc.update("insert into organizer_finance_balances(organizer_id,total_revenue,available_balance) values(?,?,?)",
                organizer, new BigDecimal("5000.00"), new BigDecimal("5000.00"));
        // A balance seeded by hand has no journal behind it, and since chặng 2 the ledger is what the
        // finance overview reads. Replaying V5 gives this fixture the opening entry a real organizer
        // would have had, so the two can be compared at all.
        replayLedgerMigration();

        var authorization = finance.authorize(registration, user, event, organizer, new BigDecimal("1250.00"), "Ticket purchase", "TESTGW");
        assertThat(authorization.getStatus()).isEqualTo("PENDING");
        finance.capture(registration);

        assertThat(jdbc.queryForObject("select status from transactions where registration_id=?", String.class, registration))
                .isEqualTo("SUCCESS");
        assertThat(jdbc.queryForObject("select total_revenue from organizer_finance_balances where organizer_id=?", BigDecimal.class, organizer))
                .isEqualByComparingTo("6250.00");
        // Chặng 5: the sale credits the escrow liability, not the organizer's payable. The revenue shows
        // up, but nothing new can be withdrawn until an admin releases the hold.
        assertThat(netDebit(organizer, "CASH_AT_PROVIDER")).isEqualByComparingTo("6250.00");
        assertThat(netCredit(organizer, "ESCROW_LIABILITY")).isEqualByComparingTo("1250.00");
        assertThat(netCredit(organizer, "ORGANIZER_PAYABLE")).isEqualByComparingTo("5000.00");
        assertThat(finance.overview(organizer).getAvailableBalance()).isEqualByComparingTo("5000.00");
        UUID hold = holdId(registration);
        assertThat(jdbc.queryForObject("select status from escrow_holds where id=?", String.class, hold)).isEqualTo("HELD");
        assertThat(jdbc.queryForObject("select amount from escrow_holds where id=?", BigDecimal.class, hold))
                .isEqualByComparingTo("1250.00");

        var release = escrow.release(hold, UUID.randomUUID(), "Event delivered; no disputes");
        assertThat(release.status()).isEqualTo("RELEASED");
        assertThat(release.fee()).isEqualByComparingTo("187.50");
        assertThat(release.net()).isEqualByComparingTo("1062.50");
        // The release debits exactly the hold, so the escrow liability is discharged to zero.
        assertThat(jdbc.queryForObject("select coalesce(sum(debit),0) from journal_lines where entry_id=("
                + "select journal_entry_id from escrow_transitions where hold_id=? and to_status='RELEASED') "
                + "and account_code='ESCROW_LIABILITY'", BigDecimal.class, hold)).isEqualByComparingTo("1250.00");
        assertThat(netCredit(organizer, "ESCROW_LIABILITY")).isEqualByComparingTo("0.00");
        assertThat(netCredit(organizer, "ORGANIZER_PAYABLE")).isEqualByComparingTo("6062.50");
        // The platform's cut lands in two places on purpose: a ledger credit (revenue) and one row in
        // transactions (the table the finance screens read). Both must carry the same 15% fee, or the
        // organizer's screen and the books would disagree about what the platform kept.
        assertThat(jdbc.queryForObject("select count(*) from transactions where type='PLATFORM_FEE' and reference=?",
                Integer.class, registration.toString())).isEqualTo(1);
        assertThat(jdbc.queryForObject("select amount from transactions where type='PLATFORM_FEE' and reference=?",
                BigDecimal.class, registration.toString())).isEqualByComparingTo("187.50");
        assertThat(finance.overview(organizer).getPlatformFee()).isEqualByComparingTo("187.50");

        var withdrawal = finance.createWithdrawal(organizer, CreateWithdrawalRequest.builder()
                .amount(new BigDecimal("1000.00")).bankName("Bank").bankAccount("123").accountOwner("Owner").build());
        assertThat(withdrawal.getStatus()).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("select available_balance from organizer_finance_balances where organizer_id=?", BigDecimal.class, organizer))
                .isEqualByComparingTo("5062.50");
        // The gate of chặng 2 still holds after the release: the number the screen shows is the number
        // the ledger holds, and the projection agrees with both. CASH_AT_PROVIDER stays whole because a
        // request only moves the money between two of the organizer's own accounts.
        assertThat(netCredit(organizer, "ORGANIZER_PAYABLE")).isEqualByComparingTo("5062.50");
        assertThat(netCredit(organizer, "PAYOUT_CLEARING")).isEqualByComparingTo("1000.00");
        assertThat(netDebit(organizer, "CASH_AT_PROVIDER")).isEqualByComparingTo("6250.00");
        assertThat(finance.overview(organizer).getAvailableBalance()).isEqualByComparingTo("5062.50");
    }

    /**
     * The platform checkout page shows the bank/QR instructions without opening PayOS. They are written
     * together with the link and must survive a reload: the second authorize call reuses the live row and
     * has to return the same instructions, not nulls.
     */
    @Test
    void paymentLinkInstructionsArePersistedAndReturnedWhenTheLinkIsReused() {
        UUID registration = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        UUID event = UUID.randomUUID();

        var first = finance.authorize(registration, user, event, null,
                new BigDecimal("1250.00"), "Ticket purchase", "TESTGW");
        assertThat(first.getQrCode()).isEqualTo("QR-" + registration);
        assertThat(first.getAccountNumber()).isEqualTo("0123456789");
        assertThat(first.getAccountName()).isEqualTo("STUB RECEIVER");
        assertThat(first.getBin()).isEqualTo("970422");
        assertThat(first.getDescription()).isEqualTo("TICKET " + registration);
        assertThat(first.getExpiredAt()).isPositive();
        assertThat(first.getAmount()).isEqualTo(1250L);

        assertThat(jdbc.queryForObject("select qr_code from payment_authorizations where registration_id=?",
                String.class, registration)).isEqualTo("QR-" + registration);
        assertThat(jdbc.queryForObject("select account_number from payment_authorizations where registration_id=?",
                String.class, registration)).isEqualTo("0123456789");
        assertThat(jdbc.queryForObject("select bank_bin from payment_authorizations where registration_id=?",
                String.class, registration)).isEqualTo("970422");
        assertThat(jdbc.queryForObject("select payment_description from payment_authorizations where registration_id=?",
                String.class, registration)).isEqualTo("TICKET " + registration);
        assertThat(jdbc.queryForObject("select payment_expires_at from payment_authorizations where registration_id=?",
                java.sql.Timestamp.class, registration)).isNotNull();

        var reused = finance.authorize(registration, user, event, null,
                new BigDecimal("1250.00"), "Ticket purchase", "TESTGW");
        assertThat(reused.getQrCode()).isEqualTo("QR-" + registration);
        assertThat(reused.getAccountNumber()).isEqualTo("0123456789");
        assertThat(reused.getExpiredAt()).isPositive();
    }

    /**
     * The gate "chuyển trạng thái sai (RELEASED → HELD) bị từ chối": only edges that have a money rule
     * exist, and a release leaves an audit row naming the admin, the reason and the journal entry.
     */
    @Test
    void anEscrowHoldMovesOnlyAlongTheEdgesThatHaveMoneyRules() {
        UUID organizer = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        UUID registration = UUID.randomUUID();
        UUID event = UUID.randomUUID();
        stubCompletedEvent(event, organizer);
        jdbc.update("insert into organizer_finance_balances(organizer_id,total_revenue,available_balance) values(?,?,?)",
                organizer, new BigDecimal("0.00"), new BigDecimal("0.00"));
        finance.authorize(registration, UUID.randomUUID(), event, organizer,
                new BigDecimal("500.00"), "Ticket", "TESTGW");
        finance.capture(registration);
        UUID hold = holdId(registration);

        assertThatThrownBy(() -> escrow.transition(hold, "REFUNDED", admin, "refund"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(409));

        assertThat(escrow.release(hold, admin, "delivered").status()).isEqualTo("RELEASED");

        assertThatThrownBy(() -> escrow.release(hold, admin, "again"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        assertThatThrownBy(() -> escrow.transition(hold, "HELD", admin, "back"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).as(e.getMessage()).isEqualTo(409));

        // The rejected moves changed no money: the hold was released exactly once, and the fee row that
        // the release wrote was not duplicated by the refused retry.
        assertThat(jdbc.queryForObject("select count(*) from transactions where type='PLATFORM_FEE' and reference=?",
                Integer.class, registration.toString())).isEqualTo(1);
        assertThat(jdbc.queryForObject("select coalesce(sum(debit),0) from journal_lines where entry_id=("
                + "select journal_entry_id from escrow_transitions where hold_id=? and to_status='RELEASED') "
                + "and account_code='ESCROW_LIABILITY'", BigDecimal.class, hold)).isEqualByComparingTo("500.00");
        assertThat(netCredit(organizer, "ESCROW_LIABILITY")).isEqualByComparingTo("0.00");
        assertThat(netCredit(organizer, "ORGANIZER_PAYABLE")).isEqualByComparingTo("425.00");
        assertThat(jdbc.queryForObject("select count(*) from escrow_transitions where hold_id=?", Integer.class, hold))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from escrow_transitions t "
                + "join journal_entries e on e.id=t.journal_entry_id "
                + "where t.hold_id=? and t.to_status='RELEASED' and t.actor_id=? and t.reason='delivered' and e.reference_id=?",
                Integer.class, hold, admin, hold)).isEqualTo(1);
        // "Release post bút toán cân bằng": the release entry balances like every other entry.
        assertThat(jdbc.queryForObject("select coalesce(sum(l.debit),0)-coalesce(sum(l.credit),0) from journal_lines l "
                + "join escrow_transitions t on t.journal_entry_id=l.entry_id where t.hold_id=?", BigDecimal.class, hold))
                .isEqualByComparingTo(BigDecimal.ZERO);
    }

    /**
     * Money that order-service has to give back must never reach the organizer: a refund request freezes
     * the hold so no release can pay it out, and resolving the refund takes it out of escrow and out of
     * the provider cash -- the organizer's payable never sees it.
     */
    @Test
    void aRefundedSaleIsFrozenInEscrowAndNeverPaidToTheOrganizer() {
        UUID organizer = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        UUID event = UUID.randomUUID();
        UUID refunded = UUID.randomUUID();
        UUID kept = UUID.randomUUID();
        stubCompletedEvent(event, organizer);
        jdbc.update("insert into organizer_finance_balances(organizer_id,total_revenue,available_balance) values(?,?,?)",
                organizer, new BigDecimal("0.00"), new BigDecimal("0.00"));
        finance.authorize(refunded, UUID.randomUUID(), event, organizer, new BigDecimal("500.00"), "Ticket", "TESTGW");
        finance.authorize(kept, UUID.randomUUID(), event, organizer, new BigDecimal("200.00"), "Ticket", "TESTGW");
        finance.capture(refunded);
        finance.capture(kept);
        UUID frozenHold = holdId(refunded);

        assertThat(escrow.freezeForRefund(refunded, "Paid after cancellation")).isEqualTo("REFUND_PENDING");
        assertThat(escrow.freezeForRefund(refunded, "redelivered")).isEqualTo("REFUND_PENDING");
        assertThatThrownBy(() -> escrow.release(frozenHold, admin, "delivered"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(409));

        // The event release pays out only the sale that stands.
        assertThat(escrow.releaseEvent(event, admin, "Event delivered"))
                .extracting(EscrowService.EscrowRelease::registrationId).containsExactly(kept);
        assertThat(netCredit(organizer, "ORGANIZER_PAYABLE")).isEqualByComparingTo("170.00");

        assertThat(escrow.refund(refunded, admin, "FT123 returned to attendee")).isEqualTo("REFUNDED");
        assertThat(escrow.refund(refunded, admin, "retry")).isEqualTo("REFUNDED");

        assertThat(jdbc.queryForObject("select status from escrow_holds where id=?", String.class, frozenHold))
                .isEqualTo("REFUNDED");
        assertThat(netCredit(organizer, "ESCROW_LIABILITY")).isEqualByComparingTo("0.00");
        assertThat(netCredit(organizer, "ORGANIZER_PAYABLE")).isEqualByComparingTo("170.00");
        assertThat(jdbc.queryForObject("select count(*) from transactions where type='REFUND' and reference=?",
                Integer.class, refunded.toString())).isEqualTo(1);
        var overview = finance.overview(organizer);
        assertThat(overview.getRefund()).isEqualByComparingTo("500.00");
        assertThat(overview.getAvailableBalance()).isEqualByComparingTo("170.00");
        assertThat(jdbc.queryForObject("select count(*) from escrow_transitions where hold_id=? "
                + "and to_status in ('REFUND_PENDING','REFUNDED')", Integer.class, frozenHold)).isEqualTo(2);
    }

    /** A refund may arrive without a freeze first, may find no hold at all, and may not undo a payout. */
    @Test
    void aRefundTakesAHeldSaleDirectlyAndRefusesOneAlreadyPaidOut() {
        UUID organizer = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        UUID event = UUID.randomUUID();
        UUID held = UUID.randomUUID();
        UUID released = UUID.randomUUID();
        stubCompletedEvent(event, organizer);
        jdbc.update("insert into organizer_finance_balances(organizer_id,total_revenue,available_balance) values(?,?,?)",
                organizer, new BigDecimal("0.00"), new BigDecimal("0.00"));
        finance.authorize(held, UUID.randomUUID(), event, organizer, new BigDecimal("300.00"), "Ticket", "TESTGW");
        finance.authorize(released, UUID.randomUUID(), event, organizer, new BigDecimal("400.00"), "Ticket", "TESTGW");
        finance.capture(held);
        finance.capture(released);
        escrow.release(holdId(released), admin, "delivered");

        assertThat(escrow.refund(held, admin, "Event cancelled")).isEqualTo("REFUNDED");
        assertThat(escrow.refund(UUID.randomUUID(), admin, "never captured")).isEqualTo("NO_HOLD");
        assertThat(escrow.freezeForRefund(UUID.randomUUID(), "never captured")).isEqualTo("NO_HOLD");
        assertThat(escrow.freezeForRefund(released, "too late")).isEqualTo("RELEASED");
        assertThatThrownBy(() -> escrow.refund(released, admin, "too late"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        assertThat(netCredit(organizer, "ESCROW_LIABILITY")).isEqualByComparingTo("0.00");
        assertThat(netCredit(organizer, "ORGANIZER_PAYABLE")).isEqualByComparingTo("340.00");
    }

    /** The gate: revenue is visible, but held money is not on the balance the withdrawal screen reads. */
    @Test
    void heldMoneyIsRevenueButIsNotWithdrawableUntilReleased() {
        UUID organizer = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        UUID registration = UUID.randomUUID();
        UUID event = UUID.randomUUID();
        stubCompletedEvent(event, organizer);
        jdbc.update("insert into organizer_finance_balances(organizer_id,total_revenue,available_balance) values(?,?,?)",
                organizer, new BigDecimal("0.00"), new BigDecimal("0.00"));
        finance.authorize(registration, UUID.randomUUID(), event, organizer,
                new BigDecimal("800.00"), "Ticket", "TESTGW");
        finance.capture(registration);

        assertThat(finance.overview(organizer).getTotalRevenue()).isEqualByComparingTo("800.00");
        assertThat(finance.overview(organizer).getAvailableBalance()).isEqualByComparingTo("0.00");
        assertThatThrownBy(() -> finance.createWithdrawal(organizer, CreateWithdrawalRequest.builder()
                .amount(new BigDecimal("800.00")).bankName("Bank").bankAccount("123").accountOwner("Owner").build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Insufficient balance");

        UUID hold = holdId(registration);
        // A release is only explainable later if it recorded who asked and why.
        assertThatThrownBy(() -> escrow.release(hold, null, "no admin"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> escrow.release(hold, admin, "  "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.queryForObject("select status from escrow_holds where id=?", String.class, hold)).isEqualTo("HELD");

        var release = escrow.release(hold, admin, "Event delivered");
        assertThat(release.fee()).isEqualByComparingTo("120.00");
        assertThat(release.net()).isEqualByComparingTo("680.00");
        assertThat(finance.overview(organizer).getAvailableBalance()).isEqualByComparingTo("680.00");
        assertThat(finance.createWithdrawal(organizer, CreateWithdrawalRequest.builder()
                .amount(new BigDecimal("680.00")).bankName("Bank").bankAccount("123").accountOwner("Owner").build())
                .getStatus()).isEqualTo("PENDING");
    }

    @Test
    void repeatedAuthorizationAndCaptureRemainIdempotent() {
        UUID organizer = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        UUID event = UUID.randomUUID();
        UUID registration = UUID.randomUUID();
        jdbc.update("insert into organizer_finance_balances(organizer_id,total_revenue,available_balance) values(?,?,?)",
                organizer, new BigDecimal("0.00"), new BigDecimal("0.00"));

        finance.authorize(registration, user, event, organizer, new BigDecimal("700.00"), "Ticket", "TESTGW");
        finance.authorize(registration, user, event, organizer, new BigDecimal("700.00"), "Ticket", "TESTGW");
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

    /**
     * V8: a payout is picked up first and settled second. The intermediate state moves no money and emits
     * no event, and only completion takes the cash out of clearing -- with the bank's reference recorded.
     */
    @Test
    void withdrawalMovesThroughProcessingBeforeTheTransferSettles() throws Exception {
        UUID organizer = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        jdbc.update("insert into organizer_finance_balances(organizer_id,total_revenue,available_balance) values(?,?,?)",
                organizer, new BigDecimal("5000.00"), new BigDecimal("5000.00"));
        replayLedgerMigration();
        var withdrawal = finance.createWithdrawal(organizer, CreateWithdrawalRequest.builder()
                .amount(new BigDecimal("1000.00")).bankName("Bank").bankAccount("123").accountOwner("Owner").build());

        var processing = finance.processWithdrawal(withdrawal.getId(), admin, "PROCESSING", "Picked up");
        assertThat(processing.getStatus()).isEqualTo("PROCESSING");
        assertThat(processing.getProcessingStartedAt()).isNotNull();
        // The money is reserved, not paid: both the ledger and the screen stay where the request left them.
        assertThat(netCredit(organizer, "ORGANIZER_PAYABLE")).isEqualByComparingTo("4000.00");
        assertThat(netCredit(organizer, "PAYOUT_CLEARING")).isEqualByComparingTo("1000.00");
        assertThat(netDebit(organizer, "CASH_AT_PROVIDER")).isEqualByComparingTo("5000.00");
        assertThat(jdbc.queryForObject("select count(*) from journal_entries where reference_id=?", Integer.class, withdrawal.getId()))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from payment_outbox where aggregate_id=? and published_at is null",
                Integer.class, withdrawal.getId())).isZero();

        proofs.upload(withdrawal.getId(), admin, new MockMultipartFile("proof", "proof.pdf", "application/pdf",
                "%PDF-1.4\n%%EOF".getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        var completed = finance.processWithdrawal(withdrawal.getId(), admin, "COMPLETED", "Transferred", "FT-2026-0001");
        assertThat(completed.getStatus()).isEqualTo("COMPLETED");
        assertThat(completed.getTransferReference()).isEqualTo("FT-2026-0001");
        assertThat(completed.getPaidAt()).isNotNull();
        assertThat(jdbc.queryForObject("select processed_by from withdrawal_requests where id=?", UUID.class, withdrawal.getId()))
                .isEqualTo(admin);
        // Settling is the only step that moves cash: clearing empties, the provider account shrinks, and
        // what the organizer can withdraw is untouched.
        assertThat(netCredit(organizer, "PAYOUT_CLEARING")).isEqualByComparingTo("0.00");
        assertThat(netDebit(organizer, "CASH_AT_PROVIDER")).isEqualByComparingTo("4000.00");
        assertThat(finance.overview(organizer).getAvailableBalance()).isEqualByComparingTo("4000.00");
        publishOutboxRows(withdrawal.getId());
    }

    /** A transfer can still fail after it was picked up; the rejection must put the money back. */
    @Test
    void rejectionAfterProcessingPutsTheMoneyBackWithoutPaying() {
        UUID organizer = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        jdbc.update("insert into organizer_finance_balances(organizer_id,total_revenue,available_balance) values(?,?,?)",
                organizer, new BigDecimal("900.00"), new BigDecimal("900.00"));
        replayLedgerMigration();
        var withdrawal = finance.createWithdrawal(organizer, CreateWithdrawalRequest.builder()
                .amount(new BigDecimal("400.00")).bankName("Bank").bankAccount("123").accountOwner("Owner").build());
        finance.processWithdrawal(withdrawal.getId(), admin, "PROCESSING", "Picked up");

        var rejected = finance.processWithdrawal(withdrawal.getId(), admin, "REJECTED", "Bank rejected the account");
        assertThat(rejected.getStatus()).isEqualTo("REJECTED");
        assertThat(rejected.getPaidAt()).isNull();
        assertThat(netCredit(organizer, "PAYOUT_CLEARING")).isEqualByComparingTo("0.00");
        assertThat(netCredit(organizer, "ORGANIZER_PAYABLE")).isEqualByComparingTo("900.00");
        assertThat(netDebit(organizer, "CASH_AT_PROVIDER")).isEqualByComparingTo("900.00");
        assertThat(finance.overview(organizer).getAvailableBalance()).isEqualByComparingTo("900.00");
        publishOutboxRows(withdrawal.getId());
    }

    /** The outbox test claims globally; a payout event left pending here would be claimed by that test. */
    private void publishOutboxRows(UUID aggregateId) {
        jdbc.update("update payment_outbox set published_at=now() where aggregate_id=?", aggregateId);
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

    /**
     * V5 runs at boot, before any fixture exists, so the opening-balance step finds nothing then. The
     * migration file is replayed here against real rows instead of restating its SQL in Java — which is
     * why every statement in V5 is idempotent.
     */
    @Test
    void openingBalanceCarriesThePreLedgerCountersIntoTheLedger() {
        UUID organizer = UUID.randomUUID();
        UUID paidUpOrganizer = UUID.randomUUID();
        jdbc.update("insert into organizer_finance_balances(organizer_id,total_revenue,available_balance) values(?,?,?)",
                organizer, new BigDecimal("900.00"), new BigDecimal("400.00"));
        jdbc.update("insert into withdrawal_requests(id,organizer_id,amount,bank_account,bank_name,account_owner,status) values(?,?,?,?,?,?,?)",
                UUID.randomUUID(), organizer, new BigDecimal("300.00"), "123", "Bank", "Owner", "PENDING");
        jdbc.update("insert into withdrawal_requests(id,organizer_id,amount,bank_account,bank_name,account_owner,status) values(?,?,?,?,?,?,?)",
                UUID.randomUUID(), organizer, new BigDecimal("200.00"), "123", "Bank", "Owner", "COMPLETED");
        // Nothing outstanding: revenue already paid out must not conjure an opening entry.
        jdbc.update("insert into organizer_finance_balances(organizer_id,total_revenue,available_balance) values(?,?,?)",
                paidUpOrganizer, new BigDecimal("500.00"), new BigDecimal("0.00"));

        replayLedgerMigration();

        assertThat(jdbc.queryForObject("select count(*) from journal_entries where idempotency_key=?", Integer.class, "opening:" + organizer))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from journal_entries where idempotency_key=?", Integer.class, "opening:" + paidUpOrganizer))
                .isZero();
        UUID entry = UUID.fromString(jdbc.queryForObject("select id::text from journal_entries where idempotency_key=?", String.class, "opening:" + organizer));
        assertThat(jdbc.queryForObject("select coalesce(sum(credit),0)-coalesce(sum(debit),0) from journal_lines where entry_id=? and account_code='ORGANIZER_PAYABLE'", BigDecimal.class, entry))
                .isEqualByComparingTo("400.00");
        assertThat(jdbc.queryForObject("select coalesce(sum(credit),0)-coalesce(sum(debit),0) from journal_lines where entry_id=? and account_code='PAYOUT_CLEARING'", BigDecimal.class, entry))
                .isEqualByComparingTo("300.00");
        assertThat(jdbc.queryForObject("select coalesce(sum(debit),0)-coalesce(sum(credit),0) from journal_lines where entry_id=? and account_code='CASH_AT_PROVIDER'", BigDecimal.class, entry))
                .isEqualByComparingTo("700.00");

        replayLedgerMigration();

        assertThat(jdbc.queryForObject("select count(*) from journal_entries where idempotency_key=?", Integer.class, "opening:" + organizer))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from journal_lines where entry_id=?", Integer.class, entry))
                .isEqualTo(3);
    }

    /** The whole-ledger invariant: no entry may move one side without the other. */
    @Test
    void everyJournalEntryBalances() {
        UUID organizer = UUID.randomUUID();
        jdbc.update("insert into organizer_finance_balances(organizer_id,total_revenue,available_balance) values(?,?,?)",
                organizer, new BigDecimal("150.00"), new BigDecimal("90.00"));
        jdbc.update("insert into withdrawal_requests(id,organizer_id,amount,bank_account,bank_name,account_owner,status) values(?,?,?,?,?,?,?)",
                UUID.randomUUID(), organizer, new BigDecimal("60.00"), "123", "Bank", "Owner", "PROCESSING");

        replayLedgerMigration();

        assertThat(jdbc.queryForObject("select count(*) from journal_lines", Integer.class)).isPositive();
        assertThat(jdbc.queryForObject("select coalesce(sum(debit),0)-coalesce(sum(credit),0) from journal_lines", BigDecimal.class))
                .isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(jdbc.queryForObject("select count(*) from (select entry_id from journal_lines "
                + "group by entry_id having coalesce(sum(debit),0) <> coalesce(sum(credit),0)) unbalanced", Integer.class))
                .isZero();
    }

    private UUID holdId(UUID registration) {
        return UUID.fromString(jdbc.queryForObject(
                "select id::text from escrow_holds where registration_id=?", String.class, registration));
    }

    private void replayLedgerMigration() {
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/migration/V5__payment_ledger.sql"));
            return null;
        });
    }

    /** Credit minus debit: the balance of a liability account such as ORGANIZER_PAYABLE. */
    private BigDecimal netCredit(UUID organizer, String accountCode) {
        return jdbc.queryForObject("select coalesce(sum(credit),0)-coalesce(sum(debit),0) from journal_lines "
                + "where account_code=? and organizer_id=?", BigDecimal.class, accountCode, organizer);
    }

    /** Debit minus credit: the balance of an asset account such as CASH_AT_PROVIDER. */
    private BigDecimal netDebit(UUID organizer, String accountCode) {
        return jdbc.queryForObject("select coalesce(sum(debit),0)-coalesce(sum(credit),0) from journal_lines "
                + "where account_code=? and organizer_id=?", BigDecimal.class, accountCode, organizer);
    }

    /** Authorisation is persisted, so it must not call a real gateway; only the ledger is under test. */
    @TestConfiguration
    static class StubGatewayConfiguration {
        @Bean
        PaymentProvider stubGateway(JdbcTemplate jdbc) {
            return new StubGateway(jdbc);
        }
    }

    static final class StubGateway implements PaymentProvider {
        private final JdbcTemplate jdbc;

        StubGateway(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public PaymentAuthorization authorize(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                              BigDecimal amount, String description) {
            // The 4.2 boundary: the intent is already visible to another connection before the gateway
            // is asked to create a payable link.
            Integer committed = jdbc.queryForObject(
                    "select count(*) from payment_authorizations where registration_id=?", Integer.class,
                    registrationId);
            if (committed == null || committed == 0)
                throw new IllegalStateException("payment intent was not committed before the gateway call");
            return new PaymentAuthorization("ORDER-" + registrationId, "PENDING",
                    "https://stub.test/" + registrationId, "stub gateway",
                    "QR-" + registrationId, "0123456789", "STUB RECEIVER", "970422",
                    amount.longValueExact(), "TICKET " + registrationId, 123456L,
                    java.time.Instant.now().plusSeconds(1800).getEpochSecond());
        }

        @Override
        public String prepareOrderCode(UUID registrationId, String abandonedOrderCode) {
            return "ORDER-" + registrationId;
        }

        @Override
        public WebhookVerification verifyWebhook(String rawBody, Map<String, String> headers) {
            return WebhookVerification.invalid("stub: no webhooks in this test");
        }

        /** The stub honours the link it minted: a retry has to reuse it, not ask for a replacement. */
        @Override
        public java.util.Optional<com.prestigeplanner.payment.provider.PaymentProvider.Snapshot> inspect(String providerOrderCode) {
            return java.util.Optional.of(new Snapshot(Snapshot.PENDING, null, null));
        }

        @Override
        public String providerName() {
            return "TESTGW";
        }
    }
}
