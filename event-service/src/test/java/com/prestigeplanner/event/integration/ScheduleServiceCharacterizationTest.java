package com.prestigeplanner.event.integration;

import com.prestigeplanner.event.EventServiceApplication;
import com.prestigeplanner.event.client.TicketCatalogPort;
import com.prestigeplanner.event.dto.request.ScheduleRequest;
import com.prestigeplanner.event.dto.response.ScheduleResponse;
import com.prestigeplanner.event.repository.ScheduleRepository;
import com.prestigeplanner.event.service.ScheduleService;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.dao.DataIntegrityViolationException;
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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Characterization tests for the schedule slice - the safety net for moving the schedule logic
 * out of {@code EventApplicationService} into {@code ScheduleServiceImpl}.
 *
 * <p>Assertions go through {@link ScheduleService} only. The public read path
 * ({@code schedules(UUID)} on a PUBLISHED event) is not on this interface, so it is pinned with
 * the slice that owns it rather than here.
 *
 * <p>Timestamps are truncated to microseconds before they are sent: the columns are TIMESTAMPTZ,
 * which stores microseconds, while {@code Instant.now()} carries nanoseconds. Without the
 * truncation an equality assertion would fail over digits the database never kept.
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
class ScheduleServiceCharacterizationTest {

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

    @Autowired ScheduleService schedules;

    /** Read the table directly, so "stored" is proved separately from "mapped back". */
    @Autowired ScheduleRepository scheduleRepository;

    /** Fixture plumbing only - inserts the event a schedule hangs off. */
    @Autowired JdbcTemplate jdbc;

    private static final String TITLE_REQUIRED = "Schedule title is required";
    private static final String DATES_REQUIRED = "Event must have valid start and end dates";
    private static final String DATES_ORDER = "Start date must be before end date";
    private static final String SCHEDULE_MISSING = "Schedule not found with id:";
    private static final String EVENT_MISSING = "Event not found with id:";

    @Test
    void createCopiesEveryFieldAndStampsBothTimestamps() {
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);
        Instant start = inHours(10);
        Instant end = inHours(12);

        ScheduleRequest request = schedule("Opening keynote", start, end);
        request.setDescription("Welcome and roadmap");
        request.setSpeaker("Ada Lovelace");
        request.setLocation("Grand Hall");
        request.setIcon("mic");
        request.setSortOrder(3);

        ScheduleResponse created = schedules.create(eventId, owner, request);

        assertThat(created.getId()).isNotNull();
        assertThat(created.getEventId()).isEqualTo(eventId);
        assertThat(created.getTitle()).isEqualTo("Opening keynote");
        assertThat(created.getDescription()).isEqualTo("Welcome and roadmap");
        assertThat(created.getSpeaker()).isEqualTo("Ada Lovelace");
        assertThat(created.getLocation()).isEqualTo("Grand Hall");
        assertThat(created.getIcon()).isEqualTo("mic");
        assertThat(created.getStartTime()).isEqualTo(start);
        assertThat(created.getEndTime()).isEqualTo(end);
        assertThat(created.getSortOrder()).isEqualTo(3);
        assertThat(created.getCreatedAt()).isNotNull();
        assertThat(created.getUpdatedAt()).isNotNull();
    }

    @Test
    void createDefaultsSortOrderToZeroAndChecksTheTitleBeforeTheDates() {
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);

        ScheduleRequest withoutSortOrder = schedule("Opening keynote", inHours(1), inHours(2));
        assertThat(schedules.create(eventId, owner, withoutSortOrder).getSortOrder()).isZero();

        // The title check runs first, so a request that is wrong in both ways reports the title.
        ScheduleRequest wrongTwice = schedule("   ", null, null);
        assertBadRequest(() -> schedules.create(eventId, owner, wrongTwice), TITLE_REQUIRED);
        assertBadRequest(() -> schedules.create(eventId, owner, schedule("", inHours(1), inHours(2))), TITLE_REQUIRED);

        // Guards run before the insert, so a rejected create leaves the single good row only.
        assertThat(scheduleRepository.findByEventIdOrderBySortOrderAscStartTimeAsc(eventId)).hasSize(1);
    }

    @Test
    void createRejectsMissingEqualOrInvertedDatesWithAnEventWordedMessage() {
        // Pinned as-is, wording included: validateDates() is shared with the event slice, so a
        // schedule reports its date problem as an "Event" problem.
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);

        assertBadRequest(() -> schedules.create(eventId, owner, schedule("Keynote", null, inHours(2))), DATES_REQUIRED);
        assertBadRequest(() -> schedules.create(eventId, owner, schedule("Keynote", inHours(1), null)), DATES_REQUIRED);
        // Equal is rejected too - the check is !start.isBefore(end), not start.isAfter(end).
        // One captured instant feeds both sides: inHours() is relative to now, so two calls
        // would differ by microseconds and quietly stop being equal.
        Instant sameMoment = inHours(1);
        assertBadRequest(
                () -> schedules.create(eventId, owner, schedule("Keynote", sameMoment, sameMoment)), DATES_ORDER);
        assertBadRequest(() -> schedules.create(eventId, owner, schedule("Keynote", inHours(3), inHours(1))), DATES_ORDER);

        assertThat(scheduleRepository.findByEventIdOrderBySortOrderAscStartTimeAsc(eventId)).isEmpty();
    }

    @Test
    void createRefusesATitleLongerThanTheColumnOnlyAtTheDatabaseLevel() {
        // Pinned as-is: there is no length check in the service, so 301 characters reach the
        // column and come back as a data-integrity failure - a 5xx, not a 400.
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);

        ScheduleRequest tooLong = schedule("x".repeat(301), inHours(1), inHours(2));
        assertThatThrownBy(() -> schedules.create(eventId, owner, tooLong))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void updateLeavesNullFieldsAloneAndWritesABlankTitleAsGiven() {
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);
        ScheduleResponse created =
                schedules.create(eventId, owner, schedule("Opening keynote", inHours(10), inHours(12)));

        ScheduleRequest patch = new ScheduleRequest();
        patch.setTitle("");
        patch.setSpeaker("Grace Hopper");
        ScheduleResponse updated = schedules.update(eventId, created.getId(), owner, patch);

        assertThat(updated.getId()).isEqualTo(created.getId());
        assertThat(updated.getSpeaker()).isEqualTo("Grace Hopper");
        // Untouched because the request left them null.
        assertThat(updated.getStartTime()).isEqualTo(created.getStartTime());
        assertThat(updated.getEndTime()).isEqualTo(created.getEndTime());
        assertThat(updated.getSortOrder()).isEqualTo(created.getSortOrder());
        // The asymmetry with create: only create() rejects a blank title, and the column is
        // NOT NULL rather than non-empty, so the empty string is written through here.
        assertThat(updated.getTitle()).isEmpty();
        assertThat(updated.getCreatedAt()).isEqualTo(created.getCreatedAt());
        assertThat(updated.getUpdatedAt()).isAfterOrEqualTo(created.getUpdatedAt());
    }

    @Test
    void updateValidatesTheMergedDatesSoHalfAnEditCanStillBeRejected() {
        // The update path fills each missing side from the stored row before validating, so
        // moving only the start past the stored end is refused even though nothing else changed.
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);
        Instant start = inHours(10);
        Instant end = inHours(12);
        ScheduleResponse created = schedules.create(eventId, owner, schedule("Opening keynote", start, end));

        ScheduleRequest startPastTheStoredEnd = new ScheduleRequest();
        startPastTheStoredEnd.setStartTime(inHours(13));
        assertBadRequest(
                () -> schedules.update(eventId, created.getId(), owner, startPastTheStoredEnd), DATES_ORDER);

        // Moving the end instead is fine, and the stored start is carried over for the check.
        Instant laterEnd = inHours(13);
        ScheduleRequest endLater = new ScheduleRequest();
        endLater.setEndTime(laterEnd);
        ScheduleResponse moved = schedules.update(eventId, created.getId(), owner, endLater);

        assertThat(moved.getStartTime()).isEqualTo(start);
        assertThat(moved.getEndTime()).isEqualTo(laterEnd);
    }

    @Test
    void findOwnedOrdersBySortOrderThenStartTimeAndStaysScopedToItsEvent() {
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);
        UUID otherEventId = draftEvent(owner);

        ScheduleResponse later = schedule(eventId, owner, "Later", 2, inHours(2));
        ScheduleResponse secondOfSameOrder = schedule(eventId, owner, "Second", 1, inHours(5));
        ScheduleResponse firstOfSameOrder = schedule(eventId, owner, "First", 1, inHours(1));
        schedule(otherEventId, owner, "Elsewhere", 1, inHours(1));

        // sort_order ASC, then start_time ASC - so a sort_order tie is broken deterministically.
        assertThat(schedules.findOwned(eventId, owner))
                .extracting(ScheduleResponse::getId)
                .containsExactly(firstOfSameOrder.getId(), secondOfSameOrder.getId(), later.getId());
        assertThat(schedules.findOwned(otherEventId, owner))
                .extracting(ScheduleResponse::getTitle)
                .containsExactly("Elsewhere");
    }

    @Test
    void unknownScheduleAndForeignEventAreNotFoundWithDifferentMessages() {
        UUID owner = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        UUID eventId = draftEvent(owner);
        ScheduleResponse created =
                schedules.create(eventId, owner, schedule("Opening keynote", inHours(10), inHours(12)));

        ScheduleRequest patch = new ScheduleRequest();
        patch.setTitle("Renamed");

        // The owner check runs first, so a foreign owner never reaches the schedule lookup and
        // is told the event is missing - which also keeps the event's existence hidden from them.
        assertNotFound(() -> schedules.update(eventId, created.getId(), stranger, patch), EVENT_MISSING);
        assertNotFound(() -> schedules.delete(eventId, created.getId(), stranger), EVENT_MISSING);
        assertNotFound(
                () -> schedules.create(UUID.randomUUID(), owner, schedule("Keynote", inHours(1), inHours(2))),
                EVENT_MISSING);

        // An id that belongs to no schedule reports the schedule itself.
        assertNotFound(() -> schedules.update(eventId, UUID.randomUUID(), owner, patch), SCHEDULE_MISSING);
        assertNotFound(() -> schedules.delete(eventId, UUID.randomUUID(), owner), SCHEDULE_MISSING);
    }

    @Test
    void deleteRemovesOnlyTheRequestedSchedule() {
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);
        ScheduleResponse doomed = schedules.create(eventId, owner, schedule("Opening keynote", inHours(1), inHours(2)));
        ScheduleResponse kept = schedules.create(eventId, owner, schedule("Closing remarks", inHours(3), inHours(4)));

        schedules.delete(eventId, doomed.getId(), owner);

        assertThat(scheduleRepository.findById(doomed.getId())).isEmpty();
        assertThat(schedules.findOwned(eventId, owner))
                .extracting(ScheduleResponse::getId)
                .containsExactly(kept.getId());
    }

    // ------------------------------------------------------------------ fixtures

    private ScheduleResponse schedule(UUID eventId, UUID owner, String title, int sortOrder, Instant start) {
        ScheduleRequest request = schedule(title, start, inHours(23));
        request.setSortOrder(sortOrder);
        return schedules.create(eventId, owner, request);
    }

    private static ScheduleRequest schedule(String title, Instant start, Instant end) {
        ScheduleRequest request = new ScheduleRequest();
        request.setTitle(title);
        request.setStartTime(start);
        request.setEndTime(end);
        return request;
    }

    /** Truncated to microseconds: TIMESTAMPTZ keeps no finer resolution than that. */
    private static Instant inHours(long hours) {
        return Instant.now().plus(hours, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MICROS);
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

    private static void assertBadRequest(ThrowingCallable call, String message) {
        assertThatThrownBy(call)
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining(message)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST));
    }

    private static void assertNotFound(ThrowingCallable call, String message) {
        assertThatThrownBy(call)
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining(message)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.NOT_FOUND));
    }
}
