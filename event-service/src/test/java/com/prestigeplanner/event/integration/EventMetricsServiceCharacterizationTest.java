package com.prestigeplanner.event.integration;

import com.prestigeplanner.event.EventServiceApplication;
import com.prestigeplanner.event.client.TicketCatalogPort;
import com.prestigeplanner.event.dto.response.EventMetricResponse;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.service.EventMetricsService;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.lang.reflect.Field;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Characterization tests for the metrics slice - the safety net for moving the metrics logic out
 * of {@code EventApplicationService} into {@code EventMetricsServiceImpl}.
 *
 * <p>The read path is asserted through {@link EventMetricsService}. The write path is not on that
 * interface: {@code incrementMetric} lives on
 * {@link com.prestigeplanner.event.repository.EventRepositoryCustom} and is reached today by the
 * Kafka consumer, so it is pinned through the repository here. It moves into
 * {@code EventMetricsServiceImpl} in the next step of the plan and this test follows it there -
 * leaving the unknown-column branch untested would be worse than a test that has to move.
 *
 * <p>Reading is a write: {@code find} calls {@code ensure} before it reads, so a GET on an event
 * that has never been counted leaves a zero row behind. That is pinned as-is rather than fixed.
 */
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
class EventMetricsServiceCharacterizationTest {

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

    @MockBean TicketCatalogPort ticketCatalog;

    @Autowired EventMetricsService metrics;

    /** The write path is not on the service interface yet - see the class comment. */
    @Autowired EventRepository eventRepository;

    /** Read the table directly, so "stored" is proved separately from "mapped back". */
    @Autowired JdbcTemplate jdbc;

    private static final String EVENT_MISSING = "Event not found with id:";

    @Test
    void findReturnsZeroesForAnEventThatHasNeverBeenCounted() {
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);
        assertThat(metricRows(eventId)).isZero();

        EventMetricResponse metric = metrics.find(eventId, owner);

        assertThat(metric.getEventId()).isEqualTo(eventId);
        assertThat(metric.getPageViews()).isZero();
        assertThat(metric.getTicketClicks()).isZero();
        assertThat(metric.getCheckoutCount()).isZero();
        assertThat(metric.getCompletedCount()).isZero();
        assertThat(metric.getCheckedInCount()).isZero();

        // Pinned as-is: the read is what creates the row. ensure() is an "on conflict do nothing"
        // insert, so a GET on an uncounted event leaves a zero row behind it.
        assertThat(metricRows(eventId)).isEqualTo(1);
    }

    @Test
    void findKeepsReturningTheSameZeroesAndDoesNotDuplicateTheRow() {
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);

        metrics.find(eventId, owner);
        EventMetricResponse second = metrics.find(eventId, owner);

        assertThat(second.getEventId()).isEqualTo(eventId);
        assertThat(second.getPageViews()).isZero();
        assertThat(metricRows(eventId)).isEqualTo(1);
    }

    @Test
    void findMapsEachCounterFromItsOwnColumn() {
        // Distinct value per column: a swap between two counters - the failure the Map-based
        // repository layer hides - shows up here as two wrong numbers instead of passing.
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);
        metricRow(eventId, 11, 22, 33, 44, 55);

        EventMetricResponse metric = metrics.find(eventId, owner);

        assertThat(metric.getPageViews()).isEqualTo(11);
        assertThat(metric.getTicketClicks()).isEqualTo(22);
        assertThat(metric.getCheckoutCount()).isEqualTo(33);
        assertThat(metric.getCompletedCount()).isEqualTo(44);
        assertThat(metric.getCheckedInCount()).isEqualTo(55);
    }

    @Test
    void theResponseIsTheEventIdAndTheFiveCountersAndNothingElse() {
        // The DTO is the HTTP contract. It carries no createdAt/updatedAt, unlike every other
        // response in this service, so a field added during the refactor changes the payload.
        assertThat(EventMetricResponse.class.getDeclaredFields())
                .extracting(Field::getName)
                .containsExactlyInAnyOrder(
                        "eventId", "pageViews", "ticketClicks", "checkoutCount", "completedCount", "checkedInCount");
    }

    @Test
    void findIsNotFoundForAForeignOwnerAndForAnEventThatDoesNotExist() {
        UUID owner = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        UUID eventId = draftEvent(owner);

        // The owner check runs first, so a stranger gets the same answer as an id that belongs
        // to nobody - which is what keeps the event's existence hidden from them.
        assertNotFound(() -> metrics.find(eventId, stranger), eventId);

        UUID unknown = UUID.randomUUID();
        assertNotFound(() -> metrics.find(unknown, owner), unknown);

        // A refused read must not leave the row behind, so the guard really does run first.
        assertThat(metricRows(eventId)).isZero();
    }

    @Test
    void incrementBumpsExactlyOneCounterAndCreatesTheRowWhenItIsMissing() {
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);
        assertThat(metricRows(eventId)).isZero();

        // No read first: incrementMetric ensures the row itself.
        eventRepository.incrementMetric(eventId, "ticket_clicks");

        assertThat(counters(eventId)).containsExactly(0L, 1L, 0L, 0L, 0L);

        eventRepository.incrementMetric(eventId, "ticket_clicks");
        eventRepository.incrementMetric(eventId, "checked_in_count");

        assertThat(counters(eventId)).containsExactly(0L, 2L, 0L, 0L, 1L);
        assertThat(metricRows(eventId)).isEqualTo(1);
    }

    @Test
    void incrementRejectsAColumnItDoesNotKnow() {
        // Pinned as-is: the column arrives as a raw String, so a typo - or a metric only the Kafka
        // consumer knows about - is a programming error surfacing as a 500, not a 400.
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);

        // The type below is an artifact of the call still going through the Spring Data proxy,
        // which runs anything the fragment throws through HibernateJpaDialect and so re-wraps the
        // plain IllegalArgumentException as InvalidDataAccessApiUsageException. Moving this method
        // into EventMetricsServiceImpl takes it off the proxy and the raw IllegalArgumentException
        // surfaces instead - the root cause stays either way, so that is what the message is
        // asserted on, and this instanceof line is expected to change in the next step.
        assertThatThrownBy(() -> eventRepository.incrementMetric(eventId, "page_viewz"))
                .isInstanceOf(InvalidDataAccessApiUsageException.class)
                .hasMessageContaining("Unsupported metric column")
                .hasRootCauseInstanceOf(IllegalArgumentException.class);

        // The rejection comes after ensure(), which commits in its own transaction, so the
        // refused call still wrote the zero row before it failed.
        assertThat(metricRows(eventId)).isEqualTo(1);
    }

    @Test
    void anUnknownEventFailsAtTheForeignKeyBecauseOnlyTheServiceChecksItExists() {
        // There is no existence check at the repository layer - the guard is ensureOwner() in the
        // service. A consumer receiving a metric for an event this database has never seen gets a
        // data-integrity failure rather than a quiet no-op.
        UUID unknown = UUID.randomUUID();

        assertThatThrownBy(() -> eventRepository.incrementMetric(unknown, "page_views"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> eventRepository.metric(unknown))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // ------------------------------------------------------------------ fixtures

    /** Counts metric rows for one event: the container is shared by every test in this class and
     * nothing rolls back between them, so a table-wide count would accumulate. */
    private int metricRows(UUID eventId) {
        return jdbc.queryForObject(
                "select count(*) from event_owned_metrics where event_id = ?", Integer.class, eventId);
    }

    /** The five counters in column order: page_views, ticket_clicks, checkout_count,
     * completed_count, checked_in_count. */
    private List<Long> counters(UUID eventId) {
        return jdbc.queryForObject(
                """
                select page_views, ticket_clicks, checkout_count, completed_count, checked_in_count
                  from event_owned_metrics
                 where event_id = ?
                """,
                (rs, row) -> List.of(
                        rs.getLong("page_views"),
                        rs.getLong("ticket_clicks"),
                        rs.getLong("checkout_count"),
                        rs.getLong("completed_count"),
                        rs.getLong("checked_in_count")),
                eventId);
    }

    /** Seats a metrics row directly, so the mapping test does not have to count its way there. */
    private void metricRow(UUID eventId, long pageViews, long ticketClicks, long checkoutCount,
                           long completedCount, long checkedInCount) {
        jdbc.update(
                """
                insert into event_owned_metrics(event_id,page_views,ticket_clicks,checkout_count,
                                                completed_count,checked_in_count)
                values(?,?,?,?,?,?)
                """,
                eventId, pageViews, ticketClicks, checkoutCount, completedCount, checkedInCount);
    }

    private UUID draftEvent(UUID organizer) {
        UUID id = UUID.randomUUID();
        Instant start = Instant.now().plus(1, ChronoUnit.DAYS);
        jdbc.update(
                """
                insert into events(id,organizer_id,title,slug,description,venue,address,city,
                                   status,start_date,end_date)
                values(?,?,?,?,?,?,?,?,cast(? as event_status),?,?)
                """,
                id,
                organizer,
                "Gala Night",
                "slug-" + id,
                "Description",
                "Grand Hall",
                "12 Sukhumvit Rd",
                "Bangkok",
                "DRAFT",
                Timestamp.from(start),
                Timestamp.from(start.plus(1, ChronoUnit.HOURS)));
        return id;
    }

    private static void assertNotFound(ThrowingCallable call, UUID id) {
        assertThatThrownBy(call)
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining(EVENT_MISSING)
                .hasMessageContaining(id.toString())
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.NOT_FOUND));
    }
}
