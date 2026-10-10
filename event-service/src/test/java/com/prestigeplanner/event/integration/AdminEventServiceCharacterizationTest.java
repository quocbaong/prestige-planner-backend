package com.prestigeplanner.event.integration;

import com.prestigeplanner.event.EventServiceApplication;
import com.prestigeplanner.event.client.TicketCatalogPort;
import com.prestigeplanner.event.dto.response.EventResponse;
import com.prestigeplanner.event.service.AdminEventService;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Characterization tests for the admin slice - the safety net for moving the admin logic out of
 * {@code EventApplicationService} into {@code AdminEventServiceImpl}.
 *
 * <p>Assertions go through {@link AdminEventService} only.
 *
 * <p>Two properties shape the tests below. Listing is a write: {@code findAll} runs the
 * elapsed-event sweep before it reads, so a GET can move rows to COMPLETED and close their sales.
 * And the four write paths guard differently - approve and reject demand a pending event, suspend
 * accepts any event and returns silently when it is already cancelled, and bulk is one transaction
 * so a single bad id in the list decides the fate of the whole batch.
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
class AdminEventServiceCharacterizationTest {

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

    @Autowired AdminEventService events;

    /** Read the table and the outbox directly, so "stored" is proved separately from "mapped back". */
    @Autowired JdbcTemplate jdbc;

    private static final String EVENT_MISSING = "Event not found with id:";
    private static final String ONLY_PENDING_APPROVE = "Only events pending approval can be approved";
    private static final String ONLY_PENDING_REJECT = "Only events pending approval can be rejected";

    @Test
    void findAllReturnsNewestFirstAndHidesDraftsThatAreNotPendingApproval() {
        UUID owner = UUID.randomUUID();
        UUID draft = event(owner, "DRAFT", false, false);
        UUID pending = event(owner, "DRAFT", false, true);
        UUID published = event(owner, "PUBLISHED", true, false);

        List<EventResponse> all = events.findAll(null);

        // Every status is listed, but a DRAFT is only listed while it is waiting for approval - so
        // of these three the draft is the one the filter drops.
        assertThat(ids(all)).contains(pending, published).doesNotContain(draft);
        // created_at DESC: the two remaining were inserted in order, one transaction each.
        assertThat(mine(ids(all), draft, pending, published)).containsExactly(published, pending);

        // The status filter runs in SQL and the DRAFT rule on top of it, so asking for DRAFT
        // still hides the draft that is not pending.
        assertThat(ids(events.findAll("DRAFT"))).contains(pending).doesNotContain(draft, published);
        assertThat(ids(events.findAll("PUBLISHED"))).contains(published).doesNotContain(draft, pending);

        // An unrecognised status is not an error, it is simply a filter that matches nothing.
        assertThat(ids(events.findAll("BANANA"))).doesNotContain(draft, pending, published);
    }

    @Test
    void findAllCompletesElapsedEventsBeforeItReads() {
        UUID owner = UUID.randomUUID();
        UUID elapsed = event(owner, "PUBLISHED", true, false, inHours(-2), inHours(-1));
        assertThat(status(elapsed)).isEqualTo("PUBLISHED");
        assertThat(salesActive(elapsed)).isTrue();

        List<EventResponse> all = events.findAll(null);

        // Pinned as-is: the GET is what completes the event and closes its sales.
        assertThat(status(elapsed)).isEqualTo("COMPLETED");
        assertThat(salesActive(elapsed)).isFalse();
        assertThat(all).filteredOn(event -> elapsed.equals(event.getId()))
                .singleElement()
                .satisfies(event -> assertThat(event.getStatus()).isEqualTo("COMPLETED"));

        // An event that has not elapsed keeps both.
        UUID upcoming = event(owner, "PUBLISHED", true, false);
        events.findAll(null);
        assertThat(status(upcoming)).isEqualTo("PUBLISHED");
        assertThat(salesActive(upcoming)).isTrue();
    }

    @Test
    void approveFlaggedTheEventWithoutPublishingItAndEmits() {
        UUID owner = UUID.randomUUID();
        UUID eventId = event(owner, "DRAFT", false, true);

        events.approve(eventId);

        // Approval is its own flag: the status is left alone, so an approved event is still DRAFT.
        assertThat(approved(eventId)).isTrue();
        assertThat(pendingApproval(eventId)).isFalse();
        assertThat(status(eventId)).isEqualTo("DRAFT");
        assertThat(outboxRows(eventId, "EventApproved")).isEqualTo(1);
        // The row holds the envelope, and emit() feeds the event's organizerId into the envelope's
        // userId slot - so the same person is named twice, under two different keys.
        assertThat(jdbc.queryForObject(
                "select payload ->> 'userId' from event_outbox where aggregate_id = ? and event_type = 'EventApproved'",
                String.class, eventId)).isEqualTo(owner.toString());
    }

    @Test
    void approveRefusesAnEventThatIsNotPendingApprovalOrDoesNotExist() {
        UUID owner = UUID.randomUUID();
        UUID unknown = UUID.randomUUID();
        UUID notPending = event(owner, "DRAFT", false, false);

        assertNotFound(() -> events.approve(unknown), unknown);
        assertConflict(() -> events.approve(notPending), ONLY_PENDING_APPROVE);
        assertThat(outboxRows(notPending, "EventApproved")).isZero();

        // Approving a second time is refused rather than ignored: the first call cleared the
        // pending flag, so the guard is what answers now.
        UUID eventId = event(owner, "DRAFT", false, true);
        events.approve(eventId);
        assertConflict(() -> events.approve(eventId), ONLY_PENDING_APPROVE);
        assertThat(outboxRows(eventId, "EventApproved")).isEqualTo(1);
    }

    @Test
    void approveReturnsSilentlyWhenTheEventIsFlaggedApprovedAndStillPending() {
        // A state the API cannot reach on its own - approve always clears the pending flag - so it
        // is seeded directly. The guard below the pending check swallows the call: no state change,
        // no event, no error.
        UUID owner = UUID.randomUUID();
        UUID eventId = event(owner, "DRAFT", true, true);

        events.approve(eventId);

        assertThat(approved(eventId)).isTrue();
        assertThat(pendingApproval(eventId)).isTrue();
        assertThat(outboxRows(eventId, "EventApproved")).isZero();
    }

    @Test
    void rejectCancelsTheEventAndClosesItsSales() {
        UUID owner = UUID.randomUUID();
        UUID eventId = event(owner, "DRAFT", false, true);
        // is_sales_active defaults to TRUE, and nothing has touched it.
        assertThat(salesActive(eventId)).isTrue();

        events.reject(eventId);

        assertThat(status(eventId)).isEqualTo("CANCELLED");
        assertThat(approved(eventId)).isFalse();
        assertThat(pendingApproval(eventId)).isFalse();
        // A cancelled event is not on sale: CANCELLED is terminal, so the flag is cleared the same
        // way the elapsed-event sweep clears it when it moves a row to COMPLETED.
        assertThat(salesActive(eventId)).isFalse();
        assertThat(cancelReason(eventId)).isEqualTo("admin_reject");
        assertThat(outboxRows(eventId, "EventCancelled")).isEqualTo(1);

        // Now that it is no longer pending, the guard answers instead of a second cancellation.
        assertConflict(() -> events.reject(eventId), ONLY_PENDING_REJECT);
        assertThat(outboxRows(eventId, "EventCancelled")).isEqualTo(1);
    }

    @Test
    void suspendCancelsAnyEventAndIsSilentWhenItIsAlreadyCancelled() {
        UUID owner = UUID.randomUUID();
        UUID unknown = UUID.randomUUID();
        // Unlike approve and reject, suspend asks nothing about approval state.
        UUID eventId = event(owner, "DRAFT", false, false);

        events.suspend(eventId);

        assertThat(status(eventId)).isEqualTo("CANCELLED");
        // Suspend shares cancel() with reject, so it closes the sales flag the same way.
        assertThat(salesActive(eventId)).isFalse();
        assertThat(cancelReason(eventId)).isEqualTo("admin_suspend");
        assertThat(outboxRows(eventId, "EventCancelled")).isEqualTo(1);

        // Suspending again returns early: no second event, no error.
        events.suspend(eventId);
        assertThat(outboxRows(eventId, "EventCancelled")).isEqualTo(1);

        assertNotFound(() -> events.suspend(unknown), unknown);
    }

    @Test
    void bulkApproveIsAllOrNothing() {
        UUID owner = UUID.randomUUID();
        UUID first = event(owner, "DRAFT", false, true);
        UUID second = event(owner, "DRAFT", false, true);
        UUID notPending = event(owner, "DRAFT", false, false);

        assertConflict(() -> events.bulk(List.of(first, notPending, second), true), ONLY_PENDING_APPROVE);

        // The batch runs in one transaction, so the ids before the bad one are rolled back too -
        // and the message names no id, so the caller cannot tell which one failed.
        assertThat(approved(first)).isFalse();
        assertThat(approved(second)).isFalse();
        assertThat(outboxRows(first, "EventApproved")).isZero();
        assertThat(outboxRows(second, "EventApproved")).isZero();

        events.bulk(List.of(first, second), true);
        assertThat(approved(first)).isTrue();
        assertThat(approved(second)).isTrue();
        assertThat(outboxRows(first, "EventApproved")).isEqualTo(1);
        assertThat(outboxRows(second, "EventApproved")).isEqualTo(1);

        // A null list is a silent no-op rather than an error.
        events.bulk(null, true);
    }

    @Test
    void bulkSuspendRoutesPendingEventsToRejectAndTheRestToSuspend() {
        UUID owner = UUID.randomUUID();
        UUID pending = event(owner, "DRAFT", false, true);
        UUID plain = event(owner, "DRAFT", false, false);

        events.bulk(List.of(pending, plain), false);

        assertThat(status(pending)).isEqualTo("CANCELLED");
        assertThat(status(plain)).isEqualTo("CANCELLED");
        // The reason is what tells the two paths apart from the outside.
        assertThat(cancelReason(pending)).isEqualTo("admin_reject");
        assertThat(cancelReason(plain)).isEqualTo("admin_suspend");
    }

    @Test
    void bulkSuspendFailsWithANoSuchElementForAnUnknownEvent() {
        // Pinned as-is: this path reads the event with orElseThrow() and no message, so an unknown
        // id escapes as a bare NoSuchElementException - a 500, where every other unknown id in this
        // service answers 404 with the id in the message.
        UUID unknown = UUID.randomUUID();

        assertThatThrownBy(() -> events.bulk(List.of(unknown), false))
                .isInstanceOf(NoSuchElementException.class);
    }

    // ------------------------------------------------------------------ fixtures

    private List<UUID> ids(List<EventResponse> responses) {
        return responses.stream().map(EventResponse::getId).toList();
    }

    /** The ids of this test's events, in the order the service returned them. */
    private static List<UUID> mine(List<UUID> returned, UUID... wanted) {
        List<UUID> owned = List.of(wanted);
        return returned.stream().filter(owned::contains).toList();
    }

    private UUID event(UUID organizer, String status, boolean approved, boolean pending) {
        return event(organizer, status, approved, pending, inHours(24), inHours(25));
    }

    private UUID event(UUID organizer, String status, boolean approved, boolean pending,
                       Instant start, Instant end) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                """
                insert into events(id,organizer_id,title,slug,description,venue,address,city,
                                   status,is_approved,is_pending_approval,start_date,end_date)
                values(?,?,?,?,?,?,?,?,cast(? as event_status),?,?,?,?)
                """,
                id,
                organizer,
                "Gala Night",
                "slug-" + id,
                "Description",
                "Grand Hall",
                "12 Sukhumvit Rd",
                "Bangkok",
                status,
                approved,
                pending,
                Timestamp.from(start),
                Timestamp.from(end));
        return id;
    }

    private static Instant inHours(long hours) {
        return Instant.now().plus(hours, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MICROS);
    }

    private String status(UUID eventId) {
        return jdbc.queryForObject("select status from events where id = ?", String.class, eventId);
    }

    private boolean approved(UUID eventId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select is_approved from events where id = ?", Boolean.class, eventId));
    }

    private boolean pendingApproval(UUID eventId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select is_pending_approval from events where id = ?", Boolean.class, eventId));
    }

    private boolean salesActive(UUID eventId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select is_sales_active from events where id = ?", Boolean.class, eventId));
    }

    /** Counts outbox rows for one aggregate: tests in this class share one container and nothing
     * rolls back between them, so a table-wide count would accumulate. */
    private int outboxRows(UUID aggregateId, String eventType) {
        return jdbc.queryForObject(
                "select count(*) from event_outbox where aggregate_id = ? and event_type = ?",
                Integer.class, aggregateId, eventType);
    }

    private String cancelReason(UUID aggregateId) {
        // The column holds the KafkaEventEnvelope, not the event itself - the service's outbox()
        // wraps the payload before it writes - so the domain field is one level in.
        return jdbc.queryForObject(
                """
                select payload -> 'payload' ->> 'reason' from event_outbox
                 where aggregate_id = ? and event_type = 'EventCancelled'
                """,
                String.class, aggregateId);
    }

    private static void assertNotFound(ThrowingCallable call, UUID id) {
        assertThatThrownBy(call)
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining(EVENT_MISSING)
                .hasMessageContaining(id.toString())
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.NOT_FOUND));
    }

    private static void assertConflict(ThrowingCallable call, String message) {
        assertThatThrownBy(call)
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining(message)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.CONFLICT));
    }
}
