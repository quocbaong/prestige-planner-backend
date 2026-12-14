package com.prestigeplanner.event.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.prestigeplanner.event.EventServiceApplication;
import com.prestigeplanner.event.client.TicketCatalogPort;
import com.prestigeplanner.event.client.TicketCatalogSnapshot;
import com.prestigeplanner.event.dto.request.CreateEventRequest;
import com.prestigeplanner.event.dto.request.EventFilterRequest;
import com.prestigeplanner.event.dto.request.ReviewRequest;
import com.prestigeplanner.event.dto.response.EventPageResponse;
import com.prestigeplanner.event.dto.response.EventResponse;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.entity.EventCategory;
import com.prestigeplanner.event.entity.EventOutboxEvent;
import com.prestigeplanner.event.entity.EventStatus;
import com.prestigeplanner.event.entity.EventTicketTypeProjection;
import com.prestigeplanner.event.entity.InvitationStatus;
import com.prestigeplanner.event.repository.EventInboxRepository;
import com.prestigeplanner.event.repository.EventMetricsRepository;
import com.prestigeplanner.event.repository.EventOutboxRepository;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.repository.InvitationRepository;
import com.prestigeplanner.event.repository.ReviewRepository;
import com.prestigeplanner.event.repository.TemplateRepository;
import com.prestigeplanner.event.service.AdminEventService;
import com.prestigeplanner.event.service.EventManagementService;
import com.prestigeplanner.event.service.EventQueryService;
import com.prestigeplanner.event.service.ReviewService;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(
        classes = EventServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
            "spring.jpa.hibernate.ddl-auto=validate",
            "spring.flyway.enabled=true",
            "prestigeplanner.event.outbox.enabled=false",
            "prestigeplanner.event.metrics-consumer.enabled=false"
        })
class EventServicePostgresIntegrationTest {
    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("event_db")
            .withUsername("event_owner")
            .withPassword("event_password");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired EventQueryService query;
    @Autowired EventManagementService management;
    @Autowired AdminEventService admin;
    @Autowired ReviewService reviews;
    @Autowired EventRepository repository;
    @Autowired EventOutboxRepository outbox;
    @Autowired EventInboxRepository inbox;
    @Autowired EventMetricsRepository metrics;
    @Autowired InvitationRepository invitations;
    @Autowired ReviewRepository reviewRepository;
    @Autowired TemplateRepository templates;
    @Autowired Flyway flyway;
    @Autowired PlatformTransactionManager transactionManager;
    @MockBean TicketCatalogPort ticketCatalog;

    @BeforeEach
    void clearOutboxBetweenTests() {
        outbox.deleteAllInBatch();
    }

    @Test
    void flywayAndJpaValidateExistingPersistenceContract() {
        // ddl-auto=validate plus flyway.enabled=true means the context above only starts when
        // the entities match the migrated schema, so reaching this line already proves the
        // persistence contract. The version used to be pinned to a literal ("5"), which went
        // stale as soon as V6 landed; asserting that nothing on the classpath is left
        // unapplied says the same thing without a magic number that rots on every migration.
        assertThat(flyway.info().current()).isNotNull();
        assertThat(flyway.info().pending()).isEmpty();
    }

    @Test
    void repositoryRoundTripFilterSortingPaginationAndApiContract() {
        UUID owner = UUID.randomUUID();
        publishedEvent(owner, "PostgreSQL Older Event");
        UUID eventId = publishedEvent(owner, "PostgreSQL Round Trip");
        publishedEvent(owner, "Other City Event");

        // Was a Map key-presence check; the repository now returns the entity, so the round trip is
        // asserted on the values that were actually written.
        Event roundTrip = repository.byOwner(eventId, owner).orElseThrow();
        assertThat(roundTrip.getId()).isEqualTo(eventId);
        assertThat(roundTrip.getTitle()).isEqualTo("PostgreSQL Round Trip");
        assertThat(repository.findById(eventId)).get()
                .satisfies(event -> {
                    assertThat(event.getCategory()).isEqualTo(EventCategory.TECH);
                    assertThat(event.getStatus()).isEqualTo(EventStatus.PUBLISHED);
                });

        UUID templateId = UUID.randomUUID();
        templates.insertTemplate(
                templateId,
                owner,
                "Enum Template",
                "contract",
                "TECH",
                "Venue",
                "Address",
                "Bangkok",
                null,
                "{}",
                "{}",
                "{}",
                "{}");
        assertThat(templates.findById(templateId)).get()
                .extracting(template -> template.getCategory())
                .isEqualTo(EventCategory.TECH);

        UUID invitationId = UUID.randomUUID();
        invitations.insertInvitation(
                invitationId,
                eventId,
                owner,
                "invite-" + invitationId + "@example.test",
                "token-" + invitationId);
        assertThat(invitations.findById(invitationId)).get()
                .extracting(invitation -> invitation.getStatus())
                .isEqualTo(InvitationStatus.PENDING);

        EventFilterRequest filter = new EventFilterRequest();
        filter.setSearch("postgresql");
        filter.setStatus("PUBLISHED");
        EventPageResponse page = query.page(filter, 0, 1);
        assertThat(page.getTotalElements()).isEqualTo(2);
        assertThat(page.getContent()).hasSize(1);
        assertThat(page.getContent().get(0).getTitle()).isEqualTo("PostgreSQL Round Trip");
        EventPageResponse secondPage = query.page(filter, 1, 1);
        assertThat(secondPage.getNumber()).isEqualTo(1);
        assertThat(secondPage.getSize()).isEqualTo(1);
        assertThat(secondPage.getTotalElements()).isEqualTo(2);
        assertThat(secondPage.getTotalPages()).isEqualTo(2);
        assertThat(secondPage.getContent()).extracting("title")
                .containsExactly("PostgreSQL Older Event");
    }

    @Test
    void locationDateAndCitySuggestionsUsePublishedActiveEvents() {
        UUID owner = UUID.randomUUID();
        Instant first = Instant.parse("2035-01-01T00:00:00Z");
        UUID a = filterEvent(owner, "Filter A", "Filteropolis", "North Hall", "River Road", first, true);
        UUID b = filterEvent(owner, "Filter B", "Otherplace", "Filter Arena", "Market Street", first.plusSeconds(3600), true);
        UUID c = filterEvent(owner, "Filter C", "Filteropolis", "West Hall", "Filter Boulevard", first.plusSeconds(7200), true);
        UUID draft = filterEvent(owner, "Filter Draft", "Filter Draft City", "Hall", "Road", first, false);
        UUID expired = filterEvent(owner, "Filter Expired", "Filter Expired City", "Hall", "Road", Instant.parse("2000-01-01T00:00:00Z"), true);
        EventFilterRequest f = new EventFilterRequest();
        f.setStatus("PUBLISHED");
        f.setCity("  FILTER  ");
        f.setEndDateFrom(Instant.now());
        f.setCategory("TECH");
        f.setIsFeatured(true);
        assertThat(repository.events(owner.toString(), null, f)).extracting(Event::getId)
                .containsExactlyInAnyOrder(a, b, c);
        f.setCity(" arena ");
        assertThat(repository.events(owner.toString(), null, f)).extracting(Event::getId).containsExactly(b);
        f.setCity(" boulevard ");
        assertThat(repository.events(owner.toString(), null, f)).extracting(Event::getId).containsExactly(c);
        f.setCity("polis");
        assertThat(repository.events(owner.toString(), null, f)).extracting(Event::getId).containsExactlyInAnyOrder(a, c);
        f.setCity("filter");
        f.setStartDateFrom(first.plusSeconds(3600));
        assertThat(repository.events(owner.toString(), null, f)).extracting(Event::getId).containsExactlyInAnyOrder(b, c);
        f.setStartDateFrom(null);
        f.setStartDateTo(first.plusSeconds(3600));
        assertThat(repository.events(owner.toString(), null, f)).extracting(Event::getId).containsExactlyInAnyOrder(a, b);
        f.setStartDateFrom(first.plusSeconds(3600));
        assertThat(repository.events(owner.toString(), null, f)).extracting(Event::getId).containsExactly(b);
        assertThat(query.cities()).contains("Filteropolis", "Otherplace")
                .doesNotContain("Filter Draft City", "Filter Expired City");
        assertThat(query.cities().stream().filter("Filteropolis"::equals).count()).isEqualTo(1);
    }

    private UUID filterEvent(UUID owner, String title, String city, String venue, String address,
            Instant start, boolean published) {
        CreateEventRequest request = request(title);
        request.setCity(city);
        request.setVenue(venue);
        request.setAddress(address);
        request.setStartDate(start);
        request.setEndDate(start.plusSeconds(1800));
        UUID id = repository.insertEvent(owner, request, UUID.randomUUID().toString());
        if (published) repository.state(id, "PUBLISHED", true, false, true);
        Event event = repository.findById(id).orElseThrow();
        event.setFeatured(true);
        repository.saveAndFlush(event);
        return id;
    }

    @Test
    void metricsInboxDuplicateDeliveryAndCorrelationAreAtomic() {
        UUID eventId = publishedEvent(UUID.randomUUID(), "Metrics Event");
        UUID messageId = UUID.randomUUID();
        assertThat(inbox.begin(messageId, "OrderCompleted", "corr-123")).isTrue();
        metrics.ensure(eventId);
        metrics.incrementCompletedCount(eventId);
        assertThat(inbox.begin(messageId, "OrderCompleted", "corr-123")).isFalse();

        assertThat(inbox.findById(messageId)).get()
                .satisfies(row -> {
                    assertThat(row.getCorrelationId()).isEqualTo("corr-123");
                    assertThat(row.getDeliveryCount()).isEqualTo(2);
                });
        assertThat(metrics.findById(eventId).orElseThrow().getCompletedCount()).isEqualTo(1);
    }

    @Test
    void outboxClaimRetryAndStaleClaimAreSafe() {
        UUID id = UUID.randomUUID();
        outbox.append(id, "event-topic", "aggregate", "EventPublished", id, "corr", "{}");
        assertThat(outbox.claimBatch("worker-a", 10, Instant.now().minusSeconds(60), 50))
                .extracting(EventOutboxEvent::getEventId).containsExactly(id);
        assertThat(outbox.claimBatch("worker-b", 10, Instant.now().minusSeconds(60), 50)).isEmpty();

        outbox.markFailed(id, "worker-a", "broker unavailable", 10);
        EventOutboxEvent failed = outbox.findById(id).orElseThrow();
        assertThat(failed.getAttempts()).isEqualTo(1);
        assertThat(failed.getLastError()).isEqualTo("broker unavailable");
        assertThat(failed.getLockedBy()).isNull();
        assertThat(failed.getNextAttemptAt()).isAfter(Instant.now());

        UUID staleId = UUID.randomUUID();
        outbox.append(staleId, "event-topic", "stale", "EventPublished", staleId, "corr", "{}");
        outbox.claimBatch("worker-a", 10, Instant.now().minusSeconds(60), 50);
        assertThat(outbox.claimBatch("worker-b", 10, Instant.now().plusSeconds(1), 50))
                .extracting(EventOutboxEvent::getEventId).contains(staleId);
    }

    @Test
    void concurrentPublishersClaimAnOutboxRowOnlyOnce() throws Exception {
        UUID id = UUID.randomUUID();
        outbox.append(id, "event-topic", "aggregate", "EventPublished", id, "corr", "{}");
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<List<EventOutboxEvent>> first = executor.submit(() ->
                    outbox.claimBatch("worker-a", 10, Instant.now().minusSeconds(60), 50));
            Future<List<EventOutboxEvent>> second = executor.submit(() ->
                    outbox.claimBatch("worker-b", 10, Instant.now().minusSeconds(60), 50));
            assertThat(first.get().size() + second.get().size()).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void domainAndOutboxRollbackTogether() {
        UUID owner = UUID.randomUUID();
        CreateEventRequest request = request("Rollback Event");
        int outboxRowsBefore = outbox.findAll().size();
        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            management.create(owner, request);
            throw new IllegalStateException("rollback test");
        })).isInstanceOf(IllegalStateException.class).hasMessage("rollback test");

        assertThat(repository.events(owner.toString(), null, null)).isEmpty();
        assertThat(outbox.findAll()).hasSize(outboxRowsBefore);
    }

    @Test
    void approvalPublishReviewAndKafkaContractRemainCompatible() {
        UUID owner = UUID.randomUUID();
        CreateEventRequest create = request("Phase Five Event");
        EventResponse event = management.create(owner, create);
        assertThat(management.submit(event.getId(), owner).getIsPendingApproval()).isTrue();
        admin.approve(event.getId());
        Instant saleStart = Instant.parse("2026-10-01T00:00:00Z");
        Instant saleEnd = Instant.parse("2026-11-01T00:00:00Z");
        TicketCatalogSnapshot standard = new TicketCatalogSnapshot(
                UUID.randomUUID(), "Standard", null, java.math.BigDecimal.ZERO, 100, 0, 5,
                saleStart, saleEnd, true, Instant.now());
        TicketCatalogSnapshot vip = new TicketCatalogSnapshot(
                UUID.randomUUID(), "VIP", null, java.math.BigDecimal.valueOf(500_000), 20, 0, 2,
                saleStart, saleEnd, true, Instant.now());
        when(ticketCatalog.snapshots(event.getId())).thenReturn(List.of(standard, vip));
        assertThat(management.publish(event.getId(), owner).getStatus()).isEqualTo("PUBLISHED");
        // publish reads the catalogue to decide whether there is anything to sell, then the
        // response mapper reads it again to project the ticket types - hence at least once.
        verify(ticketCatalog, atLeastOnce()).snapshots(event.getId());
        // Publishing must project the whole catalog, not just its first ticket type.
        List<EventTicketTypeProjection> projections = repository.projections(event.getId());
        assertThat(projections.stream().map(EventTicketTypeProjection::getName).toList())
                .containsExactlyInAnyOrder("Standard", "VIP");
        // The sale window has to survive into the projection: bookingAvailability() reads it
        // from here, so a dropped value makes a not-yet-on-sale ticket look bookable.
        EventTicketTypeProjection projectedStandard = projections.stream()
                .filter(row -> "Standard".equals(row.getName()))
                .findFirst()
                .orElseThrow();
        assertThat(projectedStandard.getSaleStartDate()).isEqualTo(saleStart);
        assertThat(projectedStandard.getSaleEndDate()).isEqualTo(saleEnd);

        ReviewRequest review = new ReviewRequest();
        review.setEventId(event.getId());
        review.setRating(java.math.BigDecimal.valueOf(5));
        review.setComment("contract");
        reviews.save(owner, review);
        // Same filter as the removed Map-returning repository method: public reviews only.
        assertThat(reviewRepository.findByEventIdAndPublicReviewTrueOrderByCreatedAtDesc(event.getId()))
                .hasSize(1);
        EventOutboxEvent published = outbox.findAll().stream()
                .filter(row -> "EventPublished".equals(row.getEventType()))
                .filter(row -> event.getId().equals(row.getAggregateId()))
                .findFirst().orElseThrow();
        assertThat(published.getTopic()).isEqualTo("prestige-planner.event.events.v1");
        assertThat(published.getEventType()).isEqualTo("EventPublished");
        assertThat(published.getEventKey()).isEqualTo(event.getId().toString());
        assertThat(published.getAggregateId()).isEqualTo(event.getId());
        assertThat(published.getPayload().path("aggregateType").asText()).isEqualTo("Event");
    }

    @Test
    void publishRefusesToOpenSalesWhenTheEventHasNoTicketTypes() {
        UUID owner = UUID.randomUUID();
        EventResponse event = management.create(owner, request("Unticketed Event"));
        management.submit(event.getId(), owner);
        admin.approve(event.getId());
        // Every other publish guard is satisfied: the event is a draft, approved, and dated.
        // The empty catalogue is the only thing left between it and an open sale.
        when(ticketCatalog.snapshots(event.getId())).thenReturn(List.of());

        assertThatThrownBy(() -> management.publish(event.getId(), owner))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("no ticket types");

        // The refusal is the whole call: the event stays a draft and nothing went on sale.
        assertThat(repository.findById(event.getId()).orElseThrow().getStatus())
                .isEqualTo(EventStatus.DRAFT);
        assertThat(repository.projections(event.getId())).isEmpty();
    }

    private UUID publishedEvent(UUID owner, String title) {
        CreateEventRequest request = request(title);
        UUID id = repository.insertEvent(owner, request, title.toLowerCase().replace(' ', '-') + "-" + UUID.randomUUID());
        repository.state(id, "PUBLISHED", true, false, true);
        return id;
    }

    private CreateEventRequest request(String title) {
        CreateEventRequest request = new CreateEventRequest();
        request.setTitle(title);
        request.setDescription("contract");
        request.setVenue("Venue");
        request.setAddress("Address");
        request.setCity("Bangkok");
        request.setStartDate(Instant.now().plusSeconds(3600));
        request.setEndDate(Instant.now().plusSeconds(7200));
        request.setCategory("TECH");
        request.setThumbnailUrl("https://cdn.test/cover.jpg");
        return request;
    }
}
