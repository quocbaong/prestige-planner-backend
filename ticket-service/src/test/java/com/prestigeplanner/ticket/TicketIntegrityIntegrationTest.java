package com.prestigeplanner.ticket;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(classes=TicketServiceApplication.class,webEnvironment=SpringBootTest.WebEnvironment.NONE,
        properties={"spring.autoconfigure.exclude=","spring.flyway.enabled=true","prestigeplanner.ticket.persistence-enabled=true"})
class TicketIntegrityIntegrationTest {
    @Container
    static PostgreSQLContainer<?> postgres=new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("ticket_db").withUsername("ticket_owner").withPassword("ticket_password");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",postgres::getJdbcUrl);
        r.add("spring.datasource.username",postgres::getUsername);
        r.add("spring.datasource.password",postgres::getPassword);
        r.add("spring.flyway.url",postgres::getJdbcUrl);
        r.add("spring.flyway.user",postgres::getUsername);
        r.add("spring.flyway.password",postgres::getPassword);
    }

    @Autowired TicketApplicationService service;
    @Autowired TicketStore store;
    @Autowired JdbcTemplate jdbc;
    @MockBean StaticQrImageProvider qrImages;

    @BeforeEach
    void stubQrStorage() {
        when(qrImages.generateAndStore(any(), anyString())).thenAnswer(inv -> "https://res.cloudinary.com/test/image/upload/eventhub/qrcodes/" + inv.getArgument(0) + ".png");
    }

    @Test
    void quoteMergesDuplicateLinesAndAppliesAggregateMaxAndSaleWindow() {
        UUID event=UUID.randomUUID();
        TicketTypeResponse type=service.create(event,new TicketTypeRequest("VIP",null,new BigDecimal("12.50"),10,2,null,null));
        TicketQuoteResponse quote=service.quote(new TicketQuoteRequest(event,List.of(
                new TicketLine(type.id(),1),new TicketLine(type.id(),1))));
        assertThat(quote.tickets()).hasSize(1);
        assertThat(quote.tickets().get(0).availableQuantity()).isEqualTo(10);
        assertThat(quote.totalAmount()).isEqualByComparingTo("25.00");

        assertThatThrownBy(() -> service.quote(new TicketQuoteRequest(event,List.of(
                new TicketLine(type.id(),1),new TicketLine(type.id(),2)))))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(x -> assertThat(((ResponseStatusException)x).getStatusCode().value()).isEqualTo(409));

        TicketTypeResponse future=service.create(event,new TicketTypeRequest("Future",null,BigDecimal.ONE,10,2,
                Instant.now().plusSeconds(3600),null));
        assertThatThrownBy(() -> service.quote(new TicketQuoteRequest(event,List.of(new TicketLine(future.id(),1)))))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(x -> assertThat(((ResponseStatusException)x).getStatusCode().value()).isEqualTo(409));
    }

    @Test
    void issuanceIsIdempotentAndCheckinIsAtomicAndPrincipalOwned() {
        UUID event=UUID.randomUUID(),registration=UUID.randomUUID(),attendee=UUID.randomUUID(),organizer=UUID.randomUUID();
        TicketTypeResponse type=service.create(event,new TicketTypeRequest("Standard",null,new BigDecimal("5.00"),5,5,null,null));
        IssueTicketRequest request=new IssueTicketRequest(registration,event,attendee,"Holder","holder@example.test",null,
                List.of(new TicketLine(type.id(),1)),false);
        List<TicketItem> issued=service.issue(request);
        assertThat(issued).hasSize(1);
        assertThat(jdbc.queryForObject("select holder_name from tickets where id=?",String.class,issued.get(0).id())).isEqualTo("Holder");
        assertThat(jdbc.queryForObject("select holder_email from tickets where id=?",String.class,issued.get(0).id())).isEqualTo("holder@example.test");
        List<TicketItem> confirmed=service.confirm(registration);
        TicketItem active=confirmed.get(0);
        assertThat(active.qrCodeToken()).startsWith("QR-");
        assertThat(active.qrImageUrl()).startsWith("https://");
        assertThat(jdbc.queryForObject("select sold_quantity from ticket_types where id=?",Integer.class,type.id())).isEqualTo(1);
        TicketItem used=store.checkin(new CheckinRequest(event,active.qrCodeToken(),null),organizer);
        assertThat(used.status()).isEqualTo("USED");
        assertThat(used.checkedInAt()).isNotNull();
        assertThat(jdbc.queryForObject("select checked_in_by from tickets where id=?",UUID.class,used.id())).isEqualTo(organizer);

        assertThatThrownBy(() -> store.checkin(new CheckinRequest(event,active.qrCodeToken(),null),organizer))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(x -> assertThat(((ResponseStatusException)x).getStatusCode().value()).isEqualTo(409));
        assertThatThrownBy(() -> store.checkin(new CheckinRequest(UUID.randomUUID(),active.qrCodeToken(),null),organizer))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(x -> assertThat(((ResponseStatusException)x).getStatusCode().value()).isEqualTo(404));

        assertThat(service.issue(request)).extracting(TicketItem::id).containsExactly(used.id());
        TicketItem confirmedAgain=service.confirm(registration).get(0);
        assertThat(confirmedAgain.qrCodeToken()).isEqualTo(active.qrCodeToken());
        assertThat(confirmedAgain.qrImageUrl()).isEqualTo(active.qrImageUrl());
        assertThat(jdbc.queryForObject("select count(*) from qr_codes where ticket_id=?",Integer.class,active.id())).isEqualTo(1);
        assertThat(jdbc.queryForObject("select sold_quantity from ticket_types where id=?",Integer.class,type.id())).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from ticket_issuance where registration_id=?",Integer.class,registration)).isEqualTo(1);
    }
    @Test
    void qrUploadFailureDoesNotChangeTicketDatabase() {
        UUID event=UUID.randomUUID(),registration=UUID.randomUUID(),attendee=UUID.randomUUID();
        TicketTypeResponse type=service.create(event,new TicketTypeRequest("Failure",null,BigDecimal.ONE,5,5,null,null));
        service.issue(new IssueTicketRequest(registration,event,attendee,"Holder","holder@example.test",null,
                List.of(new TicketLine(type.id(),1)),false));
        when(qrImages.generateAndStore(any(), anyString())).thenThrow(new IllegalStateException("storage unavailable"));
        assertThatThrownBy(() -> service.confirm(registration)).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("select sold_quantity from ticket_types where id=?",Integer.class,type.id())).isZero();
        assertThat(jdbc.queryForObject("select count(*) from qr_codes q join tickets t on t.id=q.ticket_id where t.registration_id=?",Integer.class,registration)).isZero();
    }

}
