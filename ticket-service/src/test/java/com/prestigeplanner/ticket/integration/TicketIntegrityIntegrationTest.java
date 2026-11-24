package com.prestigeplanner.ticket.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.prestigeplanner.ticket.TicketServiceApplication;
import com.prestigeplanner.ticket.client.*;
import com.prestigeplanner.ticket.config.*;
import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;
import com.prestigeplanner.ticket.qr.*;
import com.prestigeplanner.ticket.repository.TicketRepository;
import com.prestigeplanner.ticket.service.*;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@Testcontainers(disabledWithoutDocker = true)
@org.springframework.test.context.TestPropertySource(properties = "prestigeplanner.ticket.qr.secret=test-only-qr-secret-at-least-32-characters")
@SpringBootTest(
        classes = TicketServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
            "spring.autoconfigure.exclude=",
            "spring.flyway.enabled=true",
            "spring.jpa.hibernate.ddl-auto=validate",
            "prestigeplanner.ticket.persistence-enabled=true"
        })
class TicketIntegrityIntegrationTest {
    @Container
    static PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("ticket_db")
                    .withUsername("ticket_owner")
                    .withPassword("ticket_password");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", postgres::getJdbcUrl);
        r.add("spring.datasource.username", postgres::getUsername);
        r.add("spring.datasource.password", postgres::getPassword);
        r.add("spring.flyway.url", postgres::getJdbcUrl);
        r.add("spring.flyway.user", postgres::getUsername);
        r.add("spring.flyway.password", postgres::getPassword);
    }

    @Autowired TicketApplicationService service;
    @Autowired TicketRepository store;
    @Autowired DynamicQrCodec codec;
    CheckInTestOwner checkInOwner;
    @org.junit.jupiter.api.AfterEach void stopOwner() { if (checkInOwner != null) checkInOwner.close(); }
    @Autowired TicketConfirmationService confirmation;
    @Autowired JdbcTemplate jdbc;
    @MockBean StaticQrImageProvider qrImages;

    @BeforeEach
    void stubQrStorage() {
        when(qrImages.generateAndStore(any(), anyString()))
                .thenAnswer(
                        inv ->
                                "https://res.cloudinary.com/test/image/upload/prestigeplanner/qrcodes/"
                                        + inv.getArgument(0)
                                        + ".png");
    }

    @Test
    void quoteMergesDuplicateLinesAndAppliesAggregateMaxAndSaleWindow() {
        UUID event = UUID.randomUUID();
        TicketTypeResponse type =
                service.create(
                        event,
                        new CreateTicketTypeRequest(
                                "VIP", null, new BigDecimal("12.50"), 10, 2, null, null));
        TicketQuoteResponse quote =
                service.quote(
                        new TicketQuoteRequest(
                                event,
                                List.of(
                                        new TicketLineRequest(type.getId(), 1),
                                        new TicketLineRequest(type.getId(), 1))));
        assertThat(quote.getTickets()).hasSize(1);
        assertThat(quote.getTickets().get(0).getAvailableQuantity()).isEqualTo(10);
        assertThat(quote.getTotalAmount()).isEqualByComparingTo("25.00");

        assertThatThrownBy(
                        () ->
                                service.quote(
                                        new TicketQuoteRequest(
                                                event,
                                                List.of(
                                                        new TicketLineRequest(type.getId(), 1),
                                                        new TicketLineRequest(type.getId(), 2)))))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(
                        x ->
                                assertThat(((ResponseStatusException) x).getStatusCode().value())
                                        .isEqualTo(409));

        TicketTypeResponse future =
                service.create(
                        event,
                        new CreateTicketTypeRequest(
                                "Future",
                                null,
                                BigDecimal.ONE,
                                10,
                                2,
                                Instant.now().plusSeconds(3600),
                                null));
        assertThatThrownBy(
                        () ->
                                service.quote(
                                        new TicketQuoteRequest(
                                                event,
                                                List.of(new TicketLineRequest(future.getId(), 1)))))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(
                        x ->
                                assertThat(((ResponseStatusException) x).getStatusCode().value())
                                        .isEqualTo(409));
    }

    /**
     * Bug 12: a booking failed and gave its seat back, then the payment link it left behind was paid.
     * Every redelivery of that payment prepared the CANCELLED ticket again, taking a seat (sold_quantity
     * +1, a fresh QR) that no ticket owned and nothing would ever release.
     */
    @Test
    void aReleasedTicketIsNeverPreparedAgain() {
        UUID event = UUID.randomUUID(), registration = UUID.randomUUID();
        TicketTypeResponse type = service.create(event,
                new CreateTicketTypeRequest("Standard", null, new BigDecimal("5.00"), 5, 5, null, null));
        service.issue(new IssueTicketRequest(registration, event, UUID.randomUUID(), "Holder",
                "holder@example.test", null, List.of(new TicketLineRequest(type.getId(), 1)), false));
        confirmation.prepare(registration, 10);
        assertThat(sold(type.getId())).isEqualTo(1);

        store.release(registration);
        assertThat(sold(type.getId())).isZero();

        List<TicketItemResponse> again = confirmation.prepare(registration, 10);

        assertThat(sold(type.getId())).isZero();
        assertThat(again).extracting(TicketItemResponse::getStatus).containsOnly("CANCELLED");
        assertThat(jdbc.queryForObject("select count(*) from qr_codes q join tickets t on t.id = q.ticket_id "
                + "where t.registration_id = ?", Integer.class, registration)).isZero();
    }

    private int sold(UUID type) {
        return jdbc.queryForObject("select sold_quantity from ticket_types where id = ?", Integer.class, type);
    }

    @Test
    void issuanceIsIdempotentAndCheckinIsAtomicAndPrincipalOwned() throws Exception {
        UUID event = UUID.randomUUID(),
                registration = UUID.randomUUID(),
                attendee = UUID.randomUUID(),
                organizer = UUID.randomUUID();
        TicketTypeResponse type =
                service.create(
                        event,
                        new CreateTicketTypeRequest(
                                "Standard", null, new BigDecimal("5.00"), 5, 5, null, null));
        IssueTicketRequest request =
                new IssueTicketRequest(
                        registration,
                        event,
                        attendee,
                        "Holder",
                        "holder@example.test",
                        null,
                        List.of(new TicketLineRequest(type.getId(), 1)),
                        false);
        List<TicketItemResponse> issued = service.issue(request);
        assertThat(issued).hasSize(1);
        assertThat(
                        jdbc.queryForObject(
                                "select holder_name from tickets where id=?",
                                String.class,
                                issued.get(0).getId()))
                .isEqualTo("Holder");
        assertThat(
                        jdbc.queryForObject(
                                "select holder_email from tickets where id=?",
                                String.class,
                                issued.get(0).getId()))
                .isEqualTo("holder@example.test");
        List<TicketItemResponse> confirmed = service.confirm(registration);
        TicketItemResponse active = confirmed.get(0);
        assertThat(active.getQrCodeToken()).startsWith("QR-");
        assertThat(active.getQrImageUrl()).startsWith("https://");
        assertThat(
                        jdbc.queryForObject(
                                "select sold_quantity from ticket_types where id=?",
                                Integer.class,
                                type.getId()))
                .isEqualTo(1);
        checkInOwner = new CheckInTestOwner(organizer, store, confirmation, codec);
        String dynamicToken = codec.issue(active.getId(), 1).payload();
        CheckInResultResponse used =
                checkInOwner.service.checkin(new CheckInRequest(event, dynamicToken), organizer);
        assertThat(used.status()).isEqualTo("USED");
        assertThat(used.checkedInAt()).isNotNull();
        assertThat(
                        jdbc.queryForObject(
                                "select checked_in_by from tickets where id=?",
                                UUID.class,
                                used.ticketId()))
                .isEqualTo(organizer);

        assertThatThrownBy(
                        () ->
                                checkInOwner.service.checkin(
                                        new CheckInRequest(event, dynamicToken),
                                        organizer))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(
                        x ->
                                assertThat(((ResponseStatusException) x).getStatusCode().value())
                                        .isEqualTo(409));
        assertThatThrownBy(
                        () ->
                                checkInOwner.service.checkin(
                                        new CheckInRequest(
                                                UUID.randomUUID(), dynamicToken),
                                        organizer))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(
                        x ->
                                assertThat(((ResponseStatusException) x).getStatusCode().value())
                                        .isEqualTo(400));

        assertThat(service.issue(request))
                .extracting(TicketItemResponse::getId)
                .containsExactly(used.ticketId());
        TicketItemResponse confirmedAgain = service.confirm(registration).get(0);
        assertThat(confirmedAgain.getQrCodeToken()).isEqualTo(active.getQrCodeToken());
        assertThat(confirmedAgain.getQrImageUrl()).isEqualTo(active.getQrImageUrl());
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from qr_codes where ticket_id=?",
                                Integer.class,
                                active.getId()))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "select sold_quantity from ticket_types where id=?",
                                Integer.class,
                                type.getId()))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from ticket_issuance where registration_id=?",
                                Integer.class,
                                registration))
                .isEqualTo(1);
    }

    @Test
    void qrUploadFailureDoesNotChangeTicketDatabase() {
        UUID event = UUID.randomUUID(),
                registration = UUID.randomUUID(),
                attendee = UUID.randomUUID();
        TicketTypeResponse type =
                service.create(
                        event,
                        new CreateTicketTypeRequest(
                                "Failure", null, BigDecimal.ONE, 5, 5, null, null));
        service.issue(
                new IssueTicketRequest(
                        registration,
                        event,
                        attendee,
                        "Holder",
                        "holder@example.test",
                        null,
                        List.of(new TicketLineRequest(type.getId(), 1)),
                        false));
        when(qrImages.generateAndStore(any(), anyString()))
                .thenThrow(new IllegalStateException("storage unavailable"));
        assertThatThrownBy(() -> service.confirm(registration))
                .isInstanceOf(IllegalStateException.class);
        assertThat(
                        jdbc.queryForObject(
                                "select sold_quantity from ticket_types where id=?",
                                Integer.class,
                                type.getId()))
                .isZero();
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from qr_codes q join tickets t on t.id=q.ticket_id"
                                        + " where t.registration_id=?",
                                Integer.class,
                                registration))
                .isZero();
    }

    @Test
    void reportingUsesPersistedMetricsAndEventScopedTicketQuery() {
        UUID event = UUID.randomUUID();
        UUID registration = UUID.randomUUID();
        UUID attendee = UUID.randomUUID();
        TicketTypeResponse standard =
                service.create(
                        event,
                        new CreateTicketTypeRequest(
                                "Standard", null, new BigDecimal("5.00"), 4, 4, null, null));
        TicketTypeResponse vip =
                service.create(
                        event,
                        new CreateTicketTypeRequest(
                                "VIP", null, new BigDecimal("25.00"), 2, 2, null, null));

        service.issue(
                new IssueTicketRequest(
                        registration,
                        event,
                        attendee,
                        "Holder",
                        "holder@example.test",
                        null,
                        List.of(
                                new TicketLineRequest(vip.getId(), 1),
                                new TicketLineRequest(standard.getId(), 2)),
                        false));
        List<TicketItemResponse> confirmed = service.confirm(registration);

        TicketMetricResponse metrics = service.metrics(event);
        assertThat(metrics.getSoldTickets()).isEqualTo(3);
        assertThat(metrics.getActiveTickets()).isEqualTo(3);
        assertThat(metrics.getQrIssuedTickets()).isEqualTo(3);
        assertThat(metrics.getTotalCapacity()).isEqualTo(6);
        assertThat(metrics.getAvailableTickets()).isEqualTo(3);

        TicketReportResponse report = service.report(event);
        assertThat(report.getMetrics().getSoldTickets()).isEqualTo(3);
        assertThat(report.getTickets()).hasSize(3);
        assertThat(report.getTicketTypes()).extracting(TicketTypeResponse::getId)
                .containsExactly(standard.getId(), vip.getId());
        assertThat(confirmed).extracting(TicketItemResponse::getQrCodeToken)
                .allMatch(token -> token != null && token.startsWith("QR-"));
    }

    @Test
    void concurrentCheckinAllowsOnlyOneSuccessfulStateTransition() throws Exception {
        UUID event = UUID.randomUUID();
        UUID registration = UUID.randomUUID();
        UUID attendee = UUID.randomUUID();
        UUID organizer = UUID.randomUUID();
        TicketTypeResponse type =
                service.create(
                        event,
                        new CreateTicketTypeRequest(
                                "Concurrent", null, BigDecimal.ONE, 2, 2, null, null));
        service.issue(
                new IssueTicketRequest(
                        registration,
                        event,
                        attendee,
                        "Holder",
                        "holder@example.test",
                        null,
                        List.of(new TicketLineRequest(type.getId(), 1)),
                        false));
        TicketItemResponse active = service.confirm(registration).get(0);
        String token = codec.issue(active.getId(), 1).payload();
        checkInOwner = new CheckInTestOwner(organizer, store, confirmation, codec);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            var first = executor.submit(() -> concurrentCheckin(event, token, organizer, ready, start));
            var second = executor.submit(() -> concurrentCheckin(event, token, organizer, ready, start));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        } finally {
            executor.shutdownNow();
        }
    }

    private int concurrentCheckin(
            UUID event,
            String token,
            UUID organizer,
            CountDownLatch ready,
            CountDownLatch start) throws Exception {
        ready.countDown();
        start.await(10, TimeUnit.SECONDS);
        try {
            checkInOwner.service.checkin(new CheckInRequest(event, token), organizer);
            return 200;
        } catch (ResponseStatusException e) {
            return e.getStatusCode().value();
        }
    }
}
