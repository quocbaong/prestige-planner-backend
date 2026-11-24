package com.prestigeplanner.ticket.integration;

import com.prestigeplanner.ticket.TicketServiceApplication;
import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;
import com.prestigeplanner.ticket.repository.TicketRepository;
import com.prestigeplanner.ticket.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

@EnabledIfSystemProperty(named = "postgres.integration", matches = "true")
@org.springframework.test.context.TestPropertySource(properties = "prestigeplanner.ticket.qr.secret=test-only-qr-secret-at-least-32-characters")
@SpringBootTest(classes = TicketServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
        "spring.autoconfigure.exclude=", "spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate",
        "prestigeplanner.ticket.persistence-enabled=true", "prestigeplanner.ticket.qr.provider=local",
        "spring.datasource.url=${ticket.url}", "spring.datasource.username=${ticket.username}",
        "spring.datasource.password=${ticket.password}", "spring.flyway.url=${ticket.url}",
        "spring.flyway.user=${ticket.username}", "spring.flyway.password=${ticket.password}"
    })
class BookingInventoryLocalPostgresIntegrationTest {
    @Autowired TicketApplicationService service;
    @Autowired TicketConfirmationService confirmation;
    @Autowired TicketRepository store;
    @Autowired com.prestigeplanner.ticket.qr.DynamicQrCodec codec;
    @Autowired JdbcTemplate jdbc;

    private TicketTypeResponse type(UUID event, int capacity) {
        return service.create(event, new CreateTicketTypeRequest("Standard", null, BigDecimal.TEN, capacity, capacity, null, null));
    }

    private UUID issue(UUID event, UUID type) {
        UUID id = UUID.randomUUID();
        service.issue(new IssueTicketRequest(id, event, UUID.randomUUID(), "Holder", "holder@example.test", null,
                List.of(new TicketLineRequest(type, 1)), false));
        return id;
    }

    @Test
    void preparedTicketCannotCheckInUntilActivationAndRepeatedPreparationDoesNotConsumeTwice() throws Exception {
        UUID event = UUID.randomUUID();
        UUID type = type(event, 2).getId();
        UUID id = issue(event, type);
        TicketItemResponse prepared = confirmation.prepare(id, 2).get(0);
        assertThat(prepared.getStatus()).isEqualTo("PENDING");
        assertThat(prepared.getQrImageUrl()).startsWith("data:image/png;base64,");
        UUID organizer = UUID.randomUUID();
        try (CheckInTestOwner owner = new CheckInTestOwner(organizer, store, confirmation, codec)) {
        String token = codec.issue(prepared.getId(), 1).payload();
        assertThatThrownBy(() -> owner.service.checkin(new CheckInRequest(event, token), organizer))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("not valid");
        assertThat(confirmation.prepare(id, 2).get(0).getQrCodeToken()).isEqualTo(prepared.getQrCodeToken());
        assertThat(jdbc.queryForObject("select sold_quantity from ticket_types where id=?", Integer.class, type)).isEqualTo(1);
        store.activate(id);
        store.activate(id);
        assertThat(owner.service.checkin(new CheckInRequest(event, token), organizer).status()).isEqualTo("USED");
        }
        store.activate(id);
        assertThat(store.tickets(id).get(0).getStatus()).isEqualTo("USED");
    }

    @Test
    void concurrentCheckoutForLastTicketHasExactlyOneWinner() throws Exception {
        UUID event = UUID.randomUUID(), type = type(event, 1).getId();
        race(issue(event, type), issue(event, type), 10);
        assertThat(jdbc.queryForObject("select sold_quantity from ticket_types where id=?", Integer.class, type)).isEqualTo(1);
    }

    @Test
    void ticketSaleClosureBeforePreparationDoesNotConsumeInventory() {
        UUID event = UUID.randomUUID(), type = type(event, 2).getId();
        UUID id = issue(event, type);
        jdbc.update("update ticket_types set sale_end_date = now() - interval '1 second' where id=?", type);
        assertThatThrownBy(() -> confirmation.prepare(id, 2))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("not available");
        assertThat(jdbc.queryForObject("select sold_quantity from ticket_types where id=?", Integer.class, type)).isZero();
    }

    @Test
    void eventCapacityAppliesAcrossDifferentTicketTypes() throws Exception {
        UUID event = UUID.randomUUID();
        UUID first = issue(event, type(event, 5).getId());
        UUID second = issue(event, type(event, 5).getId());
        race(first, second, 1);
        assertThat(jdbc.queryForObject("select sum(sold_quantity) from ticket_types where event_id=?", Integer.class, event)).isEqualTo(1);
    }

    private void race(UUID first, UUID second, int max) throws Exception {
        CountDownLatch ready = new CountDownLatch(2), start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            var a = executor.submit(() -> prepare(first, max, ready, start));
            var b = executor.submit(() -> prepare(second, max, ready, start));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS))).containsExactlyInAnyOrder(200, 409);
        }
    }

    private int prepare(UUID id, int max, CountDownLatch ready, CountDownLatch start) throws Exception {
        ready.countDown();
        if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Concurrent test timed out");
        try { confirmation.prepare(id, max); return 200; }
        catch (ResponseStatusException e) { return e.getStatusCode().value(); }
    }
}
