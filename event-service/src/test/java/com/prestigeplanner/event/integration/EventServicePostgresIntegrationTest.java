package com.prestigeplanner.event.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.prestigeplanner.event.EventServiceApplication;
import com.prestigeplanner.event.client.*;
import com.prestigeplanner.event.config.*;
import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.dto.response.*;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.service.EventApplicationService;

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

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(
        classes = EventServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
            "prestigeplanner.event.outbox.enabled=false",
            "prestigeplanner.event.metrics-consumer.enabled=false"
        })
class EventServicePostgresIntegrationTest {
    @Container
    static PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("event_db")
                    .withUsername("event_owner")
                    .withPassword("event_password");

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
        Integer count =
                jdbc.queryForObject(
                        "select count(*) from information_schema.tables where table_schema='public'"
                            + " and table_name in"
                            + " ('events','event_outbox','event_inbox','event_settings','migration_checkpoint')",
                        Integer.class);
        assertThat(count).isEqualTo(5);
    }

    @Test
    void approvalPublishReviewAndInboxAreCompatibleAndIdempotent() {
        UUID owner = UUID.randomUUID();
        CreateEventRequest create = new CreateEventRequest();
        create.setTitle("Phase Five Event");
        create.setDescription("contract");
        create.setVenue("Venue");
        create.setAddress("Address");
        create.setCity("Bangkok");
        create.setStartDate(Instant.now().plusSeconds(3600));
        create.setEndDate(create.getStartDate().plusSeconds(3600));
        create.setCategory("TECH");
        EventResponse event = service.create(owner, create);

        assertThatThrownBy(() -> service.ownerEvent(event.getId(), UUID.randomUUID()))
                .hasMessageContaining("Event not found");
        assertThat(service.submit(event.getId(), owner).getIsPendingApproval()).isTrue();
        service.adminApprove(event.getId());
        when(ticketCatalog.ensureDefaultTicket(event.getId(), owner))
                .thenReturn(
                        new TicketCatalogSnapshot(
                                UUID.randomUUID(),
                                "Vé Phổ Thông",
                                null,
                                java.math.BigDecimal.ZERO,
                                100,
                                0,
                                5,
                                true,
                                java.time.Instant.now()));
        assertThat(service.publish(event.getId(), owner).getStatus()).isEqualTo("PUBLISHED");
        verify(ticketCatalog).ensureDefaultTicket(event.getId(), owner);

        ReviewRequest review = new ReviewRequest();
        review.setEventId(event.getId());
        review.setRating(java.math.BigDecimal.valueOf(4));
        review.setComment("first");
        service.review(owner, review);
        review.setRating(java.math.BigDecimal.valueOf(5));
        review.setComment("updated");
        assertThat(service.review(owner, review).getComment()).isEqualTo("updated");
        assertThat(repository.eventReviews(event.getId())).hasSize(1);

        UUID messageId = UUID.randomUUID();
        assertThat(repository.beginInbox(messageId, "OrderCompleted", "correlation")).isTrue();
        assertThat(repository.beginInbox(messageId, "OrderCompleted", "correlation")).isFalse();
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from event_outbox where"
                                        + " event_type='EventPublished'",
                                Integer.class))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from event_outbox where"
                                        + " event_type='EventApproved'",
                                Integer.class))
                .isEqualTo(1);
    }
}
