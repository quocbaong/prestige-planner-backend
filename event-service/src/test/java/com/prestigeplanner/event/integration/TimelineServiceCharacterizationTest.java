package com.prestigeplanner.event.integration;

import com.prestigeplanner.event.EventServiceApplication;
import com.prestigeplanner.event.client.TicketCatalogPort;
import com.prestigeplanner.event.dto.request.TimelineRequest;
import com.prestigeplanner.event.dto.response.TimelineResponse;
import com.prestigeplanner.event.repository.TimelineRepository;
import com.prestigeplanner.event.service.TimelineService;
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
 * Characterization tests for the timeline slice - the safety net for moving the timeline logic
 * out of {@code EventApplicationService} into {@code TimelineServiceImpl}.
 *
 * <p>Assertions go through {@link TimelineService} only. Note that the public read path
 * ({@code timelines(UUID)} on a PUBLISHED event) is not on this interface - it is reached
 * through another facade, so it is pinned with that slice instead of here.
 *
 * <p>Every method here takes the event id first and the owner second, and the owner check runs
 * before anything else - which is why a foreign owner reports a missing event rather than a
 * missing timeline. That ordering is pinned below.
 *
 * <p>The event fixture is a plain JDBC insert, so the timeline net cannot go red because the
 * event slice changed.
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
class TimelineServiceCharacterizationTest {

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

    @Autowired TimelineService timelines;

    /** Read the table directly, so "stored" is proved separately from "mapped back". */
    @Autowired TimelineRepository timelineRepository;

    /** Fixture plumbing only - inserts the event a timeline hangs off. */
    @Autowired JdbcTemplate jdbc;

    private static final String TITLE_REQUIRED = "Timeline title and dueDate are required";
    private static final String TIMELINE_MISSING = "Timeline not found with id:";
    private static final String EVENT_MISSING = "Event not found with id:";

    @Test
    void createFillsInTheColumnDefaultsWhenTheRequestLeavesThemOutOrBlank() {
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);

        TimelineResponse bare = timelines.create(eventId, owner, timeline("Book the hall", dueInDays(7)));

        assertThat(bare.getId()).isNotNull();
        assertThat(bare.getEventId()).isEqualTo(eventId);
        assertThat(bare.getTitle()).isEqualTo("Book the hall");
        assertThat(bare.getProgress()).isZero();
        assertThat(bare.getSortOrder()).isZero();
        assertThat(bare.getCreatedAt()).isNotNull();
        assertThat(bare.getUpdatedAt()).isNotNull();
        // The repository substitutes these two via defaultText(), which treats a blank string as
        // missing - the column defaults would only apply to SQL NULL, which never reaches here.
        assertThat(bare.getStatus()).isEqualTo("PENDING");
        assertThat(bare.getPriority()).isEqualTo("NORMAL");

        TimelineRequest blankFields = timeline("Send invitations", dueInDays(3));
        blankFields.setStatus("   ");
        blankFields.setPriority("");
        TimelineResponse stored = timelines.create(eventId, owner, blankFields);

        assertThat(stored.getStatus()).isEqualTo("PENDING");
        assertThat(stored.getPriority()).isEqualTo("NORMAL");
    }

    @Test
    void createRejectsABlankTitleOrAMissingDueDate() {
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);

        assertBadRequest(() -> timelines.create(eventId, owner, timeline(null, dueInDays(1))));
        assertBadRequest(() -> timelines.create(eventId, owner, timeline("   ", dueInDays(1))));
        assertBadRequest(() -> timelines.create(eventId, owner, timeline("Book the hall", null)));

        // The guard runs before the insert, so a rejected create leaves nothing behind.
        assertThat(timelineRepository.findByEventIdOrderBySortOrderAscDueDateAsc(eventId)).isEmpty();
    }

    @Test
    void createAcceptsAnyStatusStringBecauseTheColumnIsFreeText() {
        // Pinned as-is: unlike events (event_status) and reviews, event_timelines.status is a
        // plain VARCHAR(20) with no enum and no service-side validation, so any value is stored.
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);

        TimelineRequest request = timeline("Book the hall", dueInDays(5));
        request.setStatus("NOT_A_STATUS");
        request.setPriority("URGENT_ISH");

        TimelineResponse created = timelines.create(eventId, owner, request);

        assertThat(created.getStatus()).isEqualTo("NOT_A_STATUS");
        assertThat(created.getPriority()).isEqualTo("URGENT_ISH");
        assertThat(timelineRepository.findById(created.getId()).orElseThrow().getStatus())
                .isEqualTo("NOT_A_STATUS");
    }

    @Test
    void progressAndStatusLengthAreGuardedOnlyByTheDatabaseSoTheyEscapeAsServerErrors() {
        // Pinned as-is: @Min(0)/@Max(100) on TimelineRequest.progress live on the DTO and are
        // enforced by the web layer's @Valid. A direct service call skips them, so the CHECK
        // constraint in the database is the only guard - and nothing translates that into a 400.
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);

        TimelineRequest tooMuchProgress = timeline("Book the hall", dueInDays(5));
        tooMuchProgress.setProgress(150);
        assertThatThrownBy(() -> timelines.create(eventId, owner, tooMuchProgress))
                .isInstanceOf(DataIntegrityViolationException.class);

        // update goes through the same hole: it copies progress straight onto the entity.
        TimelineResponse created = timelines.create(eventId, owner, timeline("Book the hall", dueInDays(5)));
        TimelineRequest patch = new TimelineRequest();
        patch.setProgress(150);
        assertThatThrownBy(() -> timelines.update(eventId, created.getId(), owner, patch))
                .isInstanceOf(DataIntegrityViolationException.class);

        // status is VARCHAR(20); a longer value is rejected by the column, not by the service.
        TimelineRequest tooLongStatus = timeline("Book the hall", dueInDays(6));
        tooLongStatus.setStatus("X".repeat(21));
        assertThatThrownBy(() -> timelines.create(eventId, owner, tooLongStatus))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void updateLeavesNullFieldsAloneAndWritesABlankStatusAsGiven() {
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);
        TimelineResponse created = timelines.create(eventId, owner, timeline("Book the hall", dueInDays(9)));

        TimelineRequest patch = new TimelineRequest();
        patch.setTitle("Book the bigger hall");
        patch.setStatus("");
        patch.setProgress(40);
        TimelineResponse updated = timelines.update(eventId, created.getId(), owner, patch);

        assertThat(updated.getId()).isEqualTo(created.getId());
        assertThat(updated.getTitle()).isEqualTo("Book the bigger hall");
        assertThat(updated.getProgress()).isEqualTo(40);
        // Untouched because the request left them null.
        assertThat(updated.getPriority()).isEqualTo("NORMAL");
        assertThat(updated.getDueDate()).isEqualTo(created.getDueDate());
        // The asymmetry with create: defaultText() is only applied on insert, so a blank status
        // is written through verbatim here instead of becoming PENDING.
        assertThat(updated.getStatus()).isEmpty();
    }

    @Test
    void findOwnedOrdersBySortOrderThenDueDateAndStaysScopedToItsEvent() {
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);
        UUID otherEventId = draftEvent(owner);

        TimelineResponse later = timeline(eventId, owner, "Later", 2, dueInDays(2));
        TimelineResponse secondOfSameOrder = timeline(eventId, owner, "Second", 1, dueInDays(5));
        TimelineResponse firstOfSameOrder = timeline(eventId, owner, "First", 1, dueInDays(1));
        timeline(otherEventId, owner, "Elsewhere", 1, dueInDays(1));

        // sort_order ASC, then due_date ASC - so a sort_order tie is broken deterministically.
        assertThat(timelines.findOwned(eventId, owner))
                .extracting(TimelineResponse::getId)
                .containsExactly(firstOfSameOrder.getId(), secondOfSameOrder.getId(), later.getId());
        assertThat(timelines.findOwned(otherEventId, owner))
                .extracting(TimelineResponse::getTitle)
                .containsExactly("Elsewhere");
    }

    @Test
    void unknownTimelineAndForeignEventAreBothNotFoundWithDifferentMessages() {
        UUID owner = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        UUID eventId = draftEvent(owner);
        TimelineResponse created = timelines.create(eventId, owner, timeline("Book the hall", dueInDays(4)));

        TimelineRequest patch = new TimelineRequest();
        patch.setTitle("Renamed");

        // The owner check runs first, so a foreign owner never reaches the timeline lookup and
        // is told the event is missing - which also keeps the event's existence hidden from them.
        assertNotFound(() -> timelines.update(eventId, created.getId(), stranger, patch), EVENT_MISSING);
        assertNotFound(() -> timelines.delete(eventId, created.getId(), stranger), EVENT_MISSING);
        assertNotFound(
                () -> timelines.create(UUID.randomUUID(), owner, timeline("Book the hall", dueInDays(4))),
                EVENT_MISSING);

        // An id that belongs to no timeline reports the timeline itself.
        assertNotFound(() -> timelines.update(eventId, UUID.randomUUID(), owner, patch), TIMELINE_MISSING);
        assertNotFound(() -> timelines.delete(eventId, UUID.randomUUID(), owner), TIMELINE_MISSING);
    }

    @Test
    void deleteRemovesOnlyTheRequestedTimeline() {
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);
        TimelineResponse doomed = timelines.create(eventId, owner, timeline("Book the hall", dueInDays(4)));
        TimelineResponse kept = timelines.create(eventId, owner, timeline("Send invitations", dueInDays(8)));

        timelines.delete(eventId, doomed.getId(), owner);

        assertThat(timelineRepository.findById(doomed.getId())).isEmpty();
        assertThat(timelines.findOwned(eventId, owner))
                .extracting(TimelineResponse::getId)
                .containsExactly(kept.getId());
    }

    // ------------------------------------------------------------------ fixtures

    private TimelineResponse timeline(UUID eventId, UUID owner, String title, int sortOrder, Instant dueDate) {
        TimelineRequest request = timeline(title, dueDate);
        request.setSortOrder(sortOrder);
        return timelines.create(eventId, owner, request);
    }

    private static TimelineRequest timeline(String title, Instant dueDate) {
        TimelineRequest request = new TimelineRequest();
        request.setTitle(title);
        request.setDueDate(dueDate);
        return request;
    }

    private static Instant dueInDays(long days) {
        return Instant.now().plus(days, ChronoUnit.DAYS);
    }

    private UUID draftEvent(UUID organizer) {
        return event(organizer, "DRAFT");
    }

    /** Inserts the event columns that carry no default. The status column is an event_status enum. */
    private UUID event(UUID organizer, String status) {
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
                status,
                Timestamp.from(start),
                Timestamp.from(start.plus(1, ChronoUnit.HOURS)));
        return id;
    }

    private static void assertBadRequest(ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining(TITLE_REQUIRED)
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
