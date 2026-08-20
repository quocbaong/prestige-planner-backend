package com.prestigeplanner.event;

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

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(classes = EventServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"prestigeplanner.event.outbox.enabled=false", "prestigeplanner.event.metrics-consumer.enabled=false"})
class EventServicePostgresIntegrationTest {
    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("event_db").withUsername("event_owner").withPassword("event_password");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired EventApplicationService service;
    @Autowired EventRepository repository;
    @Autowired JdbcTemplate jdbc;
    @MockBean TicketCatalogPort ticketCatalog;

    @Test
    void flywayCreatesPhase5OwnershipTables() {
        Integer count = jdbc.queryForObject("select count(*) from information_schema.tables where table_schema='public' and table_name in ('events','event_outbox','event_inbox','event_settings','migration_checkpoint')", Integer.class);
        assertThat(count).isEqualTo(5);
    }

    @Test
    void approvalPublishReviewAndInboxAreCompatibleAndIdempotent() {
        UUID owner = UUID.randomUUID();
        EventDtos.CreateEventRequest create = new EventDtos.CreateEventRequest();
        create.title="Phase Five Event"; create.description="contract"; create.venue="Venue";
        create.address="Address"; create.city="Bangkok"; create.startDate=Instant.now().plusSeconds(3600);
        create.endDate=create.startDate.plusSeconds(3600); create.category="TECH";
        EventDtos.EventResponse event = service.create(owner, create);

        assertThatThrownBy(() -> service.ownerEvent(event.id, UUID.randomUUID())).hasMessageContaining("Event not found");
        assertThat(service.submit(event.id, owner).isPendingApproval).isTrue();
        service.adminApprove(event.id);
        when(ticketCatalog.ensureDefaultTicket(event.id,owner)).thenReturn(new TicketCatalogSnapshot(UUID.randomUUID(),"Vé Phổ Thông",null,java.math.BigDecimal.ZERO,100,0,5,true,java.time.Instant.now()));
        assertThat(service.publish(event.id, owner).status).isEqualTo("PUBLISHED");
        verify(ticketCatalog).ensureDefaultTicket(event.id, owner);

        EventDtos.ReviewRequest review = new EventDtos.ReviewRequest(); review.eventId=event.id;
        review.rating=java.math.BigDecimal.valueOf(4); review.comment="first"; service.review(owner,review);
        review.rating=java.math.BigDecimal.valueOf(5); review.comment="updated";
        assertThat(service.review(owner,review).comment).isEqualTo("updated");
        assertThat(repository.eventReviews(event.id)).hasSize(1);

        UUID messageId=UUID.randomUUID();
        assertThat(repository.beginInbox(messageId,"OrderCompleted","correlation")).isTrue();
        assertThat(repository.beginInbox(messageId,"OrderCompleted","correlation")).isFalse();
        assertThat(jdbc.queryForObject("select count(*) from event_outbox where event_type='EventPublished'",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from event_outbox where event_type='EventApproved'",Integer.class)).isEqualTo(1);
    }
}
