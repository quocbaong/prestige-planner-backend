package com.prestigeplanner.event.integration;

import com.prestigeplanner.event.EventServiceApplication;
import com.prestigeplanner.event.client.TicketCatalogPort;
import com.prestigeplanner.event.client.TicketCatalogSnapshot;
import com.prestigeplanner.event.dto.request.CreateEventRequest;
import com.prestigeplanner.event.dto.request.EventFilterRequest;
import com.prestigeplanner.event.dto.request.UpdateEventRequest;
import com.prestigeplanner.event.dto.response.EventDetailResponse;
import com.prestigeplanner.event.dto.response.EventPageResponse;
import com.prestigeplanner.event.dto.response.EventResponse;
import com.prestigeplanner.event.dto.response.EventSummaryResponse;
import com.prestigeplanner.event.dto.response.ScheduleResponse;
import com.prestigeplanner.event.dto.response.TicketTypeResponse;
import com.prestigeplanner.event.dto.response.TimelineResponse;
import com.prestigeplanner.event.service.EventManagementService;
import com.prestigeplanner.event.service.EventQueryService;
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

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * Characterization tests for the event core - the safety net for moving {@code create}, {@code update},
 * the three lifecycle transitions and the two public read paths out of {@code EventApplicationService}.
 *
 * <p>Assertions go through {@link EventManagementService} and {@link EventQueryService} only.
 *
 * <p>This is the slice every other one hangs off, so it owns the properties the rest assume: the
 * service refuses, in code, the whole payload the {@code events} row would refuse - the fields it
 * cannot be written without, the category enum label, and the width of each column - because a
 * service call skips the DTO's bean validation and no annotation expresses the rest. The slug is
 * derived from the title and is not meant to move unless the title does, and the public readers
 * differ from the owner-scoped ones by exactly one guard - they answer 404 unless the event is
 * PUBLISHED.
 *
 * <p>Nothing here is asserted table-wide: every test in the class shares one container and nothing
 * rolls back between them, so a listing assertion is scoped to the rows the test itself created -
 * by owner, or by a city of the test's own when the service hands the filter to the repository.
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
class EventCoreCharacterizationTest {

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

    /** Mocked so a publish never leaves the process: the real client would POST to ticket-service. */
    @MockBean TicketCatalogPort ticketCatalog;

    @Autowired EventManagementService management;
    @Autowired EventQueryService query;

    /** Read the tables directly, so "stored" is proved separately from "mapped back". */
    @Autowired JdbcTemplate jdbc;

    private static final String EVENT_MISSING = "Event not found with id: ";
    private static final String PUBLISHED_MISSING = "Published event not found with id: ";
    private static final String DATES_REQUIRED = "Event must have valid start and end dates";
    private static final String START_BEFORE_END = "Start date must be before end date";
    private static final String DEADLINE_AFTER_START = "Hạn đăng ký phải trước hoặc bằng thời gian bắt đầu sự kiện";
    private static final String TITLE_REQUIRED = "title is required";
    private static final String ONLY_DRAFT_SUBMIT = "Only DRAFT events can be submitted for approval";
    private static final String ALREADY_APPROVED = "Event is already approved";
    private static final String PENDING_ALREADY = "Event approval is already pending";
    private static final String NO_COVER_IMAGE =
            "Event has no cover image. Add an image before submitting for approval.";
    private static final String ALREADY_PUBLISHED = "Event is already published";
    private static final String ONLY_DRAFT_PUBLISH = "Only DRAFT events can be published";
    private static final String NOT_APPROVED = "Event is not approved. Cannot open ticket sales.";
    private static final String ONLY_PUBLISHED_SALES = "Only published events can pause/resume sales.";

    // ------------------------------------------------------------------ create

    @Test
    void createRefusesTheWholePayloadTheRowWouldRefuse() {
        UUID owner = UUID.randomUUID();
        Instant start = inHours(24);
        Instant end = inHours(25);

        // The date guard in code: both dates present and in order.
        assertBadRequest(() -> management.create(owner, request("Date Guard", null, end)), DATES_REQUIRED);
        assertBadRequest(() -> management.create(owner, request("Date Guard", start, null)), DATES_REQUIRED);
        assertBadRequest(() -> management.create(owner, request("Date Guard", end, start)), START_BEFORE_END);
        // Equal dates are refused too, because the comparison is isBefore rather than !isAfter.
        assertBadRequest(() -> management.create(owner, request("Date Guard", start, start)), START_BEFORE_END);

        // The fields the row cannot be written without are refused here now, rather than by the NOT
        // NULL constraint: a service call skips bean validation, so this used to reach the database
        // and come back a 5xx where @NotBlank produces a 400 at the web layer. Blank counts as absent,
        // because a NOT NULL column takes an empty string happily.
        assertBadRequest(() -> management.create(owner, request(null, start, end)), TITLE_REQUIRED);
        assertBadRequest(() -> management.create(owner, request("   ", start, end)), TITLE_REQUIRED);

        CreateEventRequest noVenue = request("No Venue", start, end);
        noVenue.setVenue(null);
        assertBadRequest(() -> management.create(owner, noVenue), "venue is required");

        // An update is not held to this: there, an absent field means "leave the stored value alone",
        // so the same empty request is the no-op pinned by updateRefusesTheSamePayloadsAsCreate.
    }

    @Test
    void createRequiresRegistrationDeadlineToBeAtOrBeforeStart() {
        UUID owner = UUID.randomUUID();
        Instant start = inHours(24);
        Instant end = inHours(25);

        CreateEventRequest afterStart = request("Late Deadline", start, end);
        afterStart.setRegistrationDeadline(start.plusSeconds(1));
        assertBadRequest(() -> management.create(owner, afterStart), DEADLINE_AFTER_START);

        CreateEventRequest atStart = request("Deadline At Start", start, end);
        atStart.setRegistrationDeadline(start);
        assertThat(management.create(owner, atStart).getId()).isNotNull();
    }

    @Test
    void createRefusesACategoryThatIsNotAnEnumLabelBeforeTheDatabaseSeesIt() {
        // category is a free-form String on the request and an event_category enum in the database,
        // so @Valid has nothing to say about it. The cast in insertEvent() used to be what refused an
        // unknown label, which made a payload the client can see is wrong a 5xx. The service states
        // the rule now, and names both the label it turned down and the ones it would have taken.
        UUID owner = UUID.randomUUID();
        CreateEventRequest r = request("Bad Category", inHours(24), inHours(25));
        r.setCategory("NOT_A_CATEGORY");

        assertBadRequest(() -> management.create(owner, r), "Unknown event category 'NOT_A_CATEGORY'");
        assertBadRequest(() -> management.create(owner, r), "Expected one of");

        // The guard reads the label the way the repository writes it - upper-cased - so a lower-case
        // label that is a real category is still accepted.
        CreateEventRequest lower = request("Lower Category", inHours(24), inHours(25));
        lower.setCategory("music");
        assertThat(management.create(owner, lower).getCategory()).isEqualTo("MUSIC");
    }

    @Test
    void createRefusesAFieldLongerThanItsColumnBeforeTheDatabaseSeesIt() {
        // @NotBlank is the only constraint on the title: the 300-character limit lives on the column
        // alone, so a 301-character title was a request @Valid was happy with and the database was
        // not. Every capped column on the insert is guarded the same way.
        UUID owner = UUID.randomUUID();
        Instant start = inHours(24);
        Instant end = inHours(25);

        CreateEventRequest longTitle = request("x".repeat(301), start, end);
        assertBadRequest(() -> management.create(owner, longTitle), "title must be at most 300 characters");

        CreateEventRequest longVenue = request("Long Venue", start, end);
        longVenue.setVenue("v".repeat(301));
        assertBadRequest(() -> management.create(owner, longVenue), "venue must be at most 300 characters");

        CreateEventRequest longCity = request("Long City", start, end);
        longCity.setCity("c".repeat(101));
        assertBadRequest(() -> management.create(owner, longCity), "city must be at most 100 characters");

        CreateEventRequest longTimezone = request("Long Timezone", start, end);
        longTimezone.setTimezone("t".repeat(65));
        assertBadRequest(() -> management.create(owner, longTimezone), "timezone must be at most 64 characters");

        // A title exactly on the limit is not refused: the guard is a ceiling, not an off-by-one.
        assertThat(management.create(owner, request("x".repeat(300), start, end)).getTitle())
                .hasSize(300);
    }

    @Test
    void updateRefusesTheSamePayloadsAsCreate() {
        // The PUT route carries the same contract and had the same hole - the update statement casts
        // :category and coalesces every column, so a bad label or an over-long value reached the
        // database there too. Null still means "leave the stored value alone".
        UUID owner = UUID.randomUUID();
        UUID id = management.create(owner, request("Update Guard", inHours(24), inHours(25))).getId();

        UpdateEventRequest badCategory = new UpdateEventRequest();
        badCategory.setCategory("NOT_A_CATEGORY");
        assertBadRequest(() -> management.update(id, owner, badCategory), "Unknown event category 'NOT_A_CATEGORY'");

        UpdateEventRequest longTitle = new UpdateEventRequest();
        longTitle.setTitle("x".repeat(301));
        assertBadRequest(() -> management.update(id, owner, longTitle), "title must be at most 300 characters");

        // The guarded fields are skipped when they are absent, so an all-null request is the no-op it
        // was, and a valid change still lands.
        assertThat(management.update(id, owner, new UpdateEventRequest()).getTitle())
                .isEqualTo("Update Guard");

        UpdateEventRequest rename = new UpdateEventRequest();
        rename.setTitle("Update Guard Renamed");
        assertThat(management.update(id, owner, rename).getTitle()).isEqualTo("Update Guard Renamed");
    }

    @Test
    void createDerivesTheSlugFromTheTitleWithoutDeduplicatingIt() {
        UUID owner = UUID.randomUUID();
        Instant start = inHours(24);
        Instant end = inHours(25);

        EventResponse first = management.create(owner, request("Gala Night 2026!", start, end));
        assertThat(first.getSlug()).isEqualTo("gala-night-2026");

        // The same title again lands on the same slug: the slug is a label derived from the title,
        // not a unique key, so nothing appends a suffix.
        EventResponse second = management.create(owner, request("Gala Night 2026!", start, end));
        assertThat(second.getSlug()).isEqualTo("gala-night-2026");

        // A title with nothing slug-worthy left falls back to the word "event" - and the fallback
        // is not a queue either, so the second one lands on the same word rather than a suffix.
        EventResponse third = management.create(owner, request("!!!", start, end));
        assertThat(third.getSlug()).isEqualTo("event");
        EventResponse fourth = management.create(owner, request("!!!", start, end));
        assertThat(fourth.getSlug()).isEqualTo("event");
    }

    @Test
    void createStoresTheDefaultsEmitsAndOpensAMetricsRow() {
        UUID owner = UUID.randomUUID();

        EventResponse created = management.create(owner, request("Default Probe", inHours(24), inHours(25)));

        assertThat(created.getStatus()).isEqualTo("DRAFT");
        assertThat(created.getIsApproved()).isFalse();
        assertThat(created.getIsPendingApproval()).isFalse();
        assertThat(created.getIsSalesActive()).isTrue();
        assertThat(created.getPublishedAt()).isNull();
        assertThat(created.getOrganizerId()).isEqualTo(owner);
        // category and timezone are filled in by the repository, not by the service.
        assertThat(created.getCategory()).isEqualTo("OTHER");
        assertThat(created.getTimezone()).isEqualTo("UTC");

        // Every event is born with a metrics row: insertEvent() calls metrics.ensure().
        assertThat(metricRows(created.getId())).isEqualTo(1);

        assertThat(outboxRows(created.getId(), "EventCreated")).isEqualTo(1);
        // The row holds the KafkaEventEnvelope, so the domain field is one level in - and the
        // envelope's userId slot carries the domain event's organizerId.
        assertThat(payloadField(created.getId(), "EventCreated", "eventId"))
                .isEqualTo(created.getId().toString());
        assertThat(envelopeUserId(created.getId(), "EventCreated")).isEqualTo(owner.toString());
    }

    @Test
    void createUppercasesTheCategoryAndKeepsTheTimezoneAndTagsItWasGiven() {
        UUID owner = UUID.randomUUID();
        CreateEventRequest r = request("Category Probe", inHours(24), inHours(25));
        r.setCategory("music");
        r.setTimezone("Asia/Bangkok");
        r.setTags(List.of("live", "outdoor"));

        EventResponse created = management.create(owner, r);

        assertThat(created.getCategory()).isEqualTo("MUSIC");
        assertThat(created.getTimezone()).isEqualTo("Asia/Bangkok");
        assertThat(created.getTags()).containsExactly("live", "outdoor");
    }

    // ------------------------------------------------------------------ read one owner's own events

    @Test
    void findByOwnerReturnsOnlyThatOwnersEventsNewestFirst() {
        UUID owner = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        Instant base = now();
        UUID older = seeded(owner, "Older", "PUBLISHED", inHours(24), inHours(25), base.minusSeconds(120));
        UUID newer = seeded(owner, "Newer", "DRAFT", inHours(24), inHours(25), base.minusSeconds(60));
        UUID foreign = seeded(stranger, "Foreign", "PUBLISHED", inHours(24), inHours(25), base);

        List<EventSummaryResponse> mine = management.findByOwner(owner);

        // ordered by created_at desc - the repository's SQL decides, the service only maps.
        assertThat(ids(mine)).containsExactly(newer, older);
        assertThat(ids(mine)).doesNotContain(foreign);
    }

    @Test
    void findOwnedIsNotFoundForAForeignOwnerAndForAnUnknownEvent() {
        UUID owner = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        UUID mine = seeded(owner, "Mine", "DRAFT", inHours(24), inHours(25));

        assertThat(management.findOwned(mine, owner).getId()).isEqualTo(mine);

        assertNotFound(() -> management.findOwned(mine, stranger), EVENT_MISSING + mine);
        UUID unknown = UUID.randomUUID();
        assertNotFound(() -> management.findOwned(unknown, owner), EVENT_MISSING + unknown);
    }

    // ------------------------------------------------------------------ update

    @Test
    void updateAppliesOnlyTheFieldsItIsGiven() {
        UUID owner = UUID.randomUUID();
        EventResponse created = management.create(owner, request("Update Probe", inHours(24), inHours(25)));

        UpdateEventRequest r = new UpdateEventRequest();
        r.setCity("Chiang Mai");
        EventResponse updated = management.update(created.getId(), owner, r);

        assertThat(updated.getCity()).isEqualTo("Chiang Mai");
        // The repository's update is a coalesce, so a null means "leave it alone" - and the slug
        // follows the title, so an untouched title leaves the slug alone too.
        assertThat(updated.getTitle()).isEqualTo("Update Probe");
        assertThat(updated.getSlug()).isEqualTo(created.getSlug());
        assertThat(updated.getVenue()).isEqualTo("Grand Hall");
    }

    @Test
    void updateLeavesTheSlugAloneWhenTheTitleDoesNotChange() {
        UUID owner = UUID.randomUUID();
        EventResponse created = management.create(owner, request("Slug Probe", inHours(24), inHours(25)));

        UpdateEventRequest same = new UpdateEventRequest();
        same.setTitle("Slug Probe");
        EventResponse renamedToItself = management.update(created.getId(), owner, same);

        // The slug is derived from the title alone, so re-saving the same title lands on the same
        // slug: a save that changes nothing leaves the event's public URL where it was.
        assertThat(renamedToItself.getSlug()).isEqualTo(created.getSlug());

        UpdateEventRequest rename = new UpdateEventRequest();
        rename.setTitle("Renamed Gala");
        assertThat(management.update(created.getId(), owner, rename).getSlug()).isEqualTo("renamed-gala");
    }

    @Test
    void updateValidatesTheDatesItMergesWithTheStoredOnes() {
        UUID owner = UUID.randomUUID();
        UUID id = management.create(owner, request("Date Probe", inHours(24), inHours(25))).getId();

        // Only the start is given, and it lands after the stored end, so the merge is what fails.
        UpdateEventRequest late = new UpdateEventRequest();
        late.setStartDate(inHours(48));
        assertBadRequest(() -> management.update(id, owner, late), START_BEFORE_END);

        // Both dates null is not a validation failure: the stored pair is read and re-checked.
        UpdateEventRequest cityOnly = new UpdateEventRequest();
        cityOnly.setCity("Phuket");
        assertThat(management.update(id, owner, cityOnly).getCity()).isEqualTo("Phuket");

        UUID unknown = UUID.randomUUID();
        assertNotFound(() -> management.update(unknown, owner, cityOnly), EVENT_MISSING + unknown);
    }

    @Test
    void updateRequiresEffectiveRegistrationDeadlineToBeAtOrBeforeEffectiveStart() {
        UUID owner = UUID.randomUUID();
        Instant start = inHours(24);
        Instant end = inHours(25);
        Instant deadline = inHours(23);
        CreateEventRequest create = request("Deadline Update", start, end);
        create.setRegistrationDeadline(deadline);
        UUID id = management.create(owner, create).getId();

        UpdateEventRequest afterStart = new UpdateEventRequest();
        afterStart.setRegistrationDeadline(start.plusSeconds(1));
        assertBadRequest(() -> management.update(id, owner, afterStart), DEADLINE_AFTER_START);

        UpdateEventRequest atStart = new UpdateEventRequest();
        atStart.setRegistrationDeadline(start);
        management.update(id, owner, atStart);

        // A null registrationDeadline is omitted by the coalesce update and keeps the stored value.
        UpdateEventRequest clearAttempt = new UpdateEventRequest();
        clearAttempt.setRegistrationDeadline(null);
        assertThat(management.update(id, owner, clearAttempt).getRegistrationDeadline()).isEqualTo(start);
    }

    @Test
    void updateCannotMoveStartBeforeStoredRegistrationDeadline() {
        UUID owner = UUID.randomUUID();
        Instant start = inHours(24);
        Instant end = inHours(25);
        CreateEventRequest create = request("Earlier Start", start, end);
        create.setRegistrationDeadline(inHours(23));
        UUID id = management.create(owner, create).getId();

        UpdateEventRequest earlier = new UpdateEventRequest();
        earlier.setStartDate(inHours(22));
        assertBadRequest(() -> management.update(id, owner, earlier), DEADLINE_AFTER_START);
    }

    @Test
    void updateAcceptsAnEmptyTitleAndReslugsTheEvent() {
        UUID owner = UUID.randomUUID();
        UUID id = management.create(owner, request("Empty Probe", inHours(24), inHours(25))).getId();
        // Another event already owns the bare word: the fallback is what the title derives to, not
        // the first free suffix, so the word stays taken and is reused anyway.
        management.create(owner, request("!!!", inHours(24), inHours(25)));

        UpdateEventRequest r = new UpdateEventRequest();
        r.setTitle("");
        EventResponse updated = management.update(id, owner, r);

        // "" is not null, so the coalesce writes it - the column is NOT NULL but an empty string is
        // allowed - and the slug falls back to the word "event".
        assertThat(updated.getTitle()).isEmpty();
        assertThat(updated.getSlug()).isEqualTo("event");
    }

    // ------------------------------------------------------------------ delete

    @Test
    void deleteOnlyAcceptsDraftOrCancelledEvents() {
        UUID owner = UUID.randomUUID();
        UUID draft = seeded(owner, "Deletable", "DRAFT", inHours(24), inHours(25));
        UUID cancelled = seeded(owner, "Cancelled", "CANCELLED", inHours(24), inHours(25));
        UUID published = seeded(owner, "Published", "PUBLISHED", inHours(24), inHours(25));

        assertBadRequest(
                () -> management.delete(published, owner),
                "Cannot delete event with status PUBLISHED. Only DRAFT or CANCELLED events can be deleted.");
        assertThat(rowExists(published)).isTrue();

        management.delete(draft, owner);
        management.delete(cancelled, owner);
        assertThat(rowExists(draft)).isFalse();
        assertThat(rowExists(cancelled)).isFalse();

        UUID unknown = UUID.randomUUID();
        assertNotFound(() -> management.delete(unknown, owner), EVENT_MISSING + unknown);
    }

    // ------------------------------------------------------------------ submit and publish

    @Test
    void submitOnlyAcceptsADraftAndSetsThePendingFlag() {
        UUID owner = UUID.randomUUID();
        UUID draft = seeded(owner, "Submittable", "DRAFT", inHours(24), inHours(25));
        UUID approvedDraft = seeded(
                owner, "Approved already", "DRAFT", true, false, false, inHours(24), inHours(25), now());
        UUID published = seeded(owner, "Already out", "PUBLISHED", inHours(24), inHours(25));

        assertConflict(() -> management.submit(published, owner), ONLY_DRAFT_SUBMIT);
        assertConflict(() -> management.submit(approvedDraft, owner), ALREADY_APPROVED);

        // A draft without a cover image is refused and stays unsubmitted; either image field is enough.
        assertConflict(() -> management.submit(draft, owner), NO_COVER_IMAGE);
        assertThat(outboxRows(draft, "EventApprovalRequested")).isZero();
        jdbc.update("update events set banner_url = ? where id = ?", "https://cdn.test/cover.jpg", draft);

        EventResponse submitted = management.submit(draft, owner);
        assertThat(submitted.getIsPendingApproval()).isTrue();
        // Submitting asks for approval, it does not grant it - and the status is left as DRAFT.
        assertThat(submitted.getStatus()).isEqualTo("DRAFT");
        assertThat(submitted.getIsApproved()).isFalse();
        assertThat(outboxRows(draft, "EventApprovalRequested")).isEqualTo(1);

        // The second call is answered by the pending guard, and nothing is emitted twice.
        assertConflict(() -> management.submit(draft, owner), PENDING_ALREADY);
        assertThat(outboxRows(draft, "EventApprovalRequested")).isEqualTo(1);
    }

    @Test
    void publishNeedsADraftThatIsApprovedAndOpensSales() {
        UUID owner = UUID.randomUUID();
        UUID unapproved = seeded(owner, "Not approved", "DRAFT", inHours(24), inHours(25));
        UUID cancelled = seeded(
                owner, "Cancelled", "CANCELLED", true, false, false, inHours(24), inHours(25), now());
        UUID alreadyPublished = seeded(owner, "Already out", "PUBLISHED", inHours(24), inHours(25));
        UUID approved =
                seeded(owner, "Approved", "DRAFT", true, true, false, inHours(24), inHours(25), now());

        assertConflict(() -> management.publish(unapproved, owner), NOT_APPROVED);
        assertConflict(() -> management.publish(cancelled, owner), ONLY_DRAFT_PUBLISH);
        assertConflict(() -> management.publish(alreadyPublished, owner), ALREADY_PUBLISHED);

        // publish refuses an event whose live catalogue is empty, so the approved draft needs
        // something to sell before it can go on sale.
        when(ticketCatalog.snapshots(approved))
                .thenReturn(List.of(TicketCatalogSnapshot.builder()
                        .id(UUID.randomUUID())
                        .name("Standard")
                        .price(new BigDecimal("100.00"))
                        .totalQuantity(50)
                        .soldQuantity(0)
                        .active(true)
                        .build()));

        EventResponse result = management.publish(approved, owner);

        assertThat(result.getStatus()).isEqualTo("PUBLISHED");
        assertThat(result.getPublishedAt()).isNotNull();
        // Publishing clears the pending flag but leaves the approval and sales flags where they are.
        assertThat(result.getIsPendingApproval()).isFalse();
        assertThat(result.getIsApproved()).isTrue();
        assertThat(result.getIsSalesActive()).isTrue();
        assertThat(outboxRows(approved, "EventPublished")).isEqualTo(1);
    }

    @Test
    void toggleSalesFlipsTheFlagOnAPublishedEventAndRefusesAnythingElse() {
        UUID owner = UUID.randomUUID();
        UUID draft = seeded(owner, "Draft", "DRAFT", inHours(24), inHours(25));
        UUID published = seeded(owner, "Published", "PUBLISHED", inHours(24), inHours(25));

        assertBadRequest(() -> management.toggleSales(draft, owner), ONLY_PUBLISHED_SALES);

        assertThat(management.toggleSales(published, owner).getIsSalesActive()).isFalse();
        assertThat(management.toggleSales(published, owner).getIsSalesActive()).isTrue();

        // Pinned as-is: unlike submit and publish, this transition emits nothing at all.
        assertThat(outboxRows(published)).isZero();
    }

    // ------------------------------------------------------------------ the public readers

    @Test
    void pageForcesPublishedAndFutureAndMutatesTheFilterItWasHanded() {
        UUID owner = UUID.randomUUID();
        String city = "Filterville-" + UUID.randomUUID();
        UUID publishedFuture = seeded(owner, "Public", "PUBLISHED", inHours(24), inHours(25));
        UUID draftFuture = seeded(owner, "Draft", "DRAFT", inHours(24), inHours(25));
        UUID publishedElapsed = seeded(owner, "Elapsed", "PUBLISHED", inHours(-2), inHours(-1));
        inCity(publishedFuture, city);
        inCity(draftFuture, city);
        inCity(publishedElapsed, city);

        EventFilterRequest filter = new EventFilterRequest();
        filter.setStatus("DRAFT");
        filter.setCity(city);

        EventPageResponse page = query.page(filter, 0, 10);

        // The caller's own object comes back changed: the service writes its two constraints into
        // it, which is why the status handed in is not the status that was used.
        assertThat(filter.getStatus()).isEqualTo("PUBLISHED");
        assertThat(filter.getEndDateFrom()).isNotNull();

        // A DRAFT is not public, and neither is an event that has already finished.
        assertThat(ids(page.getContent())).containsExactly(publishedFuture);
        assertThat(page.getTotalElements()).isEqualTo(1);
    }

    @Test
    void pageSlicesInMemoryAndClampsPageAndSize() {
        UUID owner = UUID.randomUUID();
        String city = "Paginationville-" + UUID.randomUUID();
        Instant base = now();
        UUID oldest = seeded(owner, "First", "PUBLISHED", inHours(24), inHours(25), base.minusSeconds(180));
        UUID middle = seeded(owner, "Second", "PUBLISHED", inHours(24), inHours(25), base.minusSeconds(120));
        UUID newest = seeded(owner, "Third", "PUBLISHED", inHours(24), inHours(25), base.minusSeconds(60));
        inCity(oldest, city);
        inCity(middle, city);
        inCity(newest, city);

        EventFilterRequest filter = new EventFilterRequest();
        filter.setCity(city);

        // The whole list is loaded and then sliced in memory, so the totals describe the table.
        EventPageResponse firstPage = query.page(filter, 0, 2);
        assertThat(ids(firstPage.getContent())).containsExactly(newest, middle);
        assertThat(firstPage.getNumber()).isZero();
        assertThat(firstPage.getSize()).isEqualTo(2);
        assertThat(firstPage.getTotalElements()).isEqualTo(3);
        assertThat(firstPage.getTotalPages()).isEqualTo(2);

        assertThat(ids(query.page(filter, 1, 2).getContent())).containsExactly(oldest);

        // A page past the end is empty, not an error, and the asked-for number is echoed back.
        EventPageResponse past = query.page(filter, 7, 2);
        assertThat(past.getContent()).isEmpty();
        assertThat(past.getNumber()).isEqualTo(7);

        // Negative page and zero size are clamped to one rather than refused.
        EventPageResponse clamped = query.page(filter, -3, 0);
        assertThat(clamped.getNumber()).isZero();
        assertThat(clamped.getSize()).isEqualTo(1);
        assertThat(clamped.getContent()).hasSize(1);
    }

    @Test
    void featuredTakesTheTwoNewestPublishedFeaturedEvents() {
        UUID owner = UUID.randomUUID();
        Instant base = now();
        UUID oldest = seeded(
                owner, "F1", "PUBLISHED", false, false, true, inHours(24), inHours(25), base.minusSeconds(180));
        UUID middle = seeded(
                owner, "F2", "PUBLISHED", false, false, true, inHours(24), inHours(25), base.minusSeconds(120));
        UUID newest = seeded(
                owner, "F3", "PUBLISHED", false, false, true, inHours(24), inHours(25), base.minusSeconds(60));
        UUID draftFeatured =
                seeded(owner, "F4", "DRAFT", false, false, true, inHours(24), inHours(25), base);

        List<EventSummaryResponse> featured = query.featured();

        // The flag alone is not enough: the event also has to be published and still to come. The
        // cap of two is applied after the repository's created_at desc ordering, so it drops the
        // oldest.
        assertThat(ids(featured)).containsExactly(newest, middle);
        assertThat(ids(featured)).doesNotContain(oldest, draftFeatured);
    }

    @Test
    void upcomingIsPublishedFutureAndSortedByStartDate() {
        UUID owner = UUID.randomUUID();
        // Start dates run against the insertion order, so a missing sort is visible rather than
        // accidentally correct.
        for (int i = 0; i < 3; i++) {
            seeded(owner, "Upcoming " + i, "PUBLISHED", inHours(100 - i), inHours(101 - i));
        }
        seeded(owner, "Upcoming draft", "DRAFT", inHours(1), inHours(2));

        List<EventSummaryResponse> upcoming = query.upcoming();

        // Other tests' published events share this container, so only the shape is pinned here:
        // published, sorted by start date ascending, and never more than ten.
        assertThat(upcoming).hasSizeLessThanOrEqualTo(10);
        assertThat(upcoming).allSatisfy(event -> assertThat(event.getStatus()).isEqualTo("PUBLISHED"));
        assertThat(upcoming).extracting(EventSummaryResponse::getStartDate).isSorted();
    }

    @Test
    void detailResolvesByImmutableIdAndRefusesAnythingNotPublished() {
        UUID owner = UUID.randomUUID();
        UUID published = seeded(owner, "Detail Probe", "PUBLISHED", inHours(24), inHours(25));
        UUID draft = seeded(owner, "Detail Draft", "DRAFT", inHours(24), inHours(25));

        EventDetailResponse found = query.detail(published);

        assertThat(found.getId()).isEqualTo(published);
        assertThat(found.getTitle()).isEqualTo("Detail Probe");
        // The detail mapper builds the organizer out of the event row alone, so only the id is set.
        assertThat(found.getOrganizer().getId()).isEqualTo(owner);
        assertThat(found.getOrganizer().getFullName()).isNull();
        assertThat(found.getOrganizer().getEmail()).isNull();
        assertThat(found.getTicketTypes()).isEmpty();

        // The read carries the published filter, so a draft's id reads as missing - the same answer
        // and the same wording the two child listings give.
        assertNotFound(() -> query.detail(draft), PUBLISHED_MISSING + draft);
        UUID unknown = UUID.randomUUID();
        assertNotFound(() -> query.detail(unknown), PUBLISHED_MISSING + unknown);
    }

    @Test
    void aCompletedEventStaysReadableByIdButACancelledOneDoesNot() {
        // Live 2026-11-26: an attendee's order linked to its Event, which had since COMPLETED, and
        // both web and mobile got a 404. Decision: the single-Event reads (detail, schedules,
        // timelines) also serve COMPLETED Events read-only; listings and booking stay PUBLISHED-only.
        UUID owner = UUID.randomUUID();
        UUID completed = seeded(owner, "Already Held", "COMPLETED", inHours(-26), inHours(-25));
        UUID cancelled = seeded(owner, "Called Off", "CANCELLED", inHours(24), inHours(25));
        UUID schedule = childSchedule(completed);
        childTimeline(completed);

        assertThat(query.detail(completed).getTitle()).isEqualTo("Already Held");
        assertThat(query.schedules(completed)).extracting(ScheduleResponse::getId).containsExactly(schedule);
        assertThat(query.timelines(completed)).hasSize(1);

        assertNotFound(() -> query.detail(cancelled), PUBLISHED_MISSING + cancelled);
        assertNotFound(() -> query.schedules(cancelled), PUBLISHED_MISSING + cancelled);
    }

    @Test
    void detailStillResolvesAnEventAfterItsTitleChanges() {
        UUID owner = UUID.randomUUID();
        UUID id = seeded(owner, "Before The Rename", "PUBLISHED", inHours(24), inHours(25));
        assertThat(query.detail(id).getTitle()).isEqualTo("Before The Rename");

        UpdateEventRequest rename = new UpdateEventRequest();
        rename.setTitle("After The Rename");

        // The rename moves the slug - the decorative half of the public URL - while the id a reader
        // already holds keeps resolving to the same event. This is what makes a shared link durable.
        assertThat(management.update(id, owner, rename).getSlug()).isEqualTo("after-the-rename");

        EventDetailResponse reopened = query.detail(id);
        assertThat(reopened.getId()).isEqualTo(id);
        assertThat(reopened.getTitle()).isEqualTo("After The Rename");
        assertThat(reopened.getSlug()).isEqualTo("after-the-rename");
    }

    @Test
    void thePublicSchedulesAndTimelinesAnswer404ForAnythingNotPublished() {
        UUID owner = UUID.randomUUID();
        UUID published = seeded(owner, "With children", "PUBLISHED", inHours(24), inHours(25));
        UUID draft = seeded(owner, "Draft with children", "DRAFT", inHours(24), inHours(25));
        UUID withoutChildren = seeded(owner, "No children", "PUBLISHED", inHours(24), inHours(25));
        UUID schedule = childSchedule(published);
        childTimeline(published);
        childSchedule(draft);

        assertThat(query.schedules(published)).extracting(ScheduleResponse::getId).containsExactly(schedule);
        assertThat(query.timelines(published)).extracting(TimelineResponse::getId).hasSize(1);
        // An event with no children is an empty list, not a 404 - the guard is about the event.
        assertThat(query.schedules(withoutChildren)).isEmpty();

        // Pinned as-is: these two public readers answer 404 for an unpublished event, and their
        // message names it a "Published event" rather than the event the caller asked about.
        assertNotFound(() -> query.schedules(draft), PUBLISHED_MISSING + draft);
        assertNotFound(() -> query.timelines(draft), PUBLISHED_MISSING + draft);
    }

    @Test
    void theEventSummaryTakesItsTicketTotalsFromTheLiveCatalog() {
        UUID owner = UUID.randomUUID();
        UUID id = seeded(owner, "Totals Probe", "PUBLISHED", inHours(24), inHours(25));
        TicketCatalogSnapshot standard = TicketCatalogSnapshot.builder()
                .id(UUID.randomUUID())
                .name("Standard")
                .price(new BigDecimal("100.00"))
                .totalQuantity(50)
                .soldQuantity(3)
                .active(true)
                .build();
        when(ticketCatalog.snapshots(id)).thenReturn(List.of(standard));

        EventResponse found = management.findOwned(id, owner);

        // A non-empty live read refreshes the stored projection and drives both totals: attendees
        // are the sold quantities, revenue is price times quantity.
        assertThat(found.getTicketTypes()).extracting(TicketTypeResponse::getName).containsExactly("Standard");
        assertThat(found.getCurrentAttendees()).isEqualTo(3);
        assertThat(found.getRevenue()).isEqualByComparingTo("300.00");
        assertThat(projectionRows(id)).isEqualTo(1);
    }

    // ------------------------------------------------------------------ fixtures

    private static List<UUID> ids(List<? extends EventSummaryResponse> responses) {
        return responses.stream().map(EventSummaryResponse::getId).toList();
    }

    private static CreateEventRequest request(String title, Instant start, Instant end) {
        CreateEventRequest r = new CreateEventRequest();
        r.setTitle(title);
        r.setDescription("An evening of music");
        r.setVenue("Grand Hall");
        r.setAddress("12 Sukhumvit Rd");
        r.setCity("Bangkok");
        r.setStartDate(start);
        r.setEndDate(end);
        return r;
    }

    private UUID seeded(UUID organizer, String title, String status, Instant start, Instant end) {
        return seeded(organizer, title, status, false, false, false, start, end, now());
    }

    private UUID seeded(
            UUID organizer, String title, String status, Instant start, Instant end, Instant createdAt) {
        return seeded(organizer, title, status, false, false, false, start, end, createdAt);
    }

    /** Seeds a row directly, so a test can start from a state the API cannot reach on its own. */
    private UUID seeded(UUID organizer, String title, String status, boolean approved, boolean pending,
                        boolean featured, Instant start, Instant end, Instant createdAt) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                """
                insert into events(id,organizer_id,title,slug,description,venue,address,city,
                                   status,is_approved,is_pending_approval,is_featured,
                                   start_date,end_date,created_at)
                values(?,?,?,?,?,?,?,?,cast(? as event_status),?,?,?,?,?,?)
                """,
                id,
                organizer,
                title,
                "slug-" + id,
                "Description",
                "Grand Hall",
                "12 Sukhumvit Rd",
                "Bangkok",
                status,
                approved,
                pending,
                featured,
                Timestamp.from(start),
                Timestamp.from(end),
                Timestamp.from(createdAt.truncatedTo(ChronoUnit.MICROS)));
        return id;
    }

    private UUID childSchedule(UUID eventId) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "insert into event_schedules(id,event_id,title,start_time,end_time) values(?,?,?,?,?)",
                id, eventId, "Opening keynote", Timestamp.from(inHours(24)), Timestamp.from(inHours(25)));
        return id;
    }

    private void childTimeline(UUID eventId) {
        jdbc.update(
                "insert into event_timelines(id,event_id,title,due_date) values(?,?,?,?)",
                UUID.randomUUID(), eventId, "Confirm the venue", Timestamp.from(inHours(24)));
    }

    /** Narrows the public listing to this test's rows: the service hands the city filter through. */
    private void inCity(UUID eventId, String city) {
        jdbc.update("update events set city = ? where id = ?", city, eventId);
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private static Instant inHours(long hours) {
        return Instant.now().plus(hours, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MICROS);
    }

    private boolean rowExists(UUID eventId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists(select 1 from events where id = ?)", Boolean.class, eventId));
    }

    private int metricRows(UUID eventId) {
        return jdbc.queryForObject(
                "select count(*) from event_owned_metrics where event_id = ?", Integer.class, eventId);
    }

    private int projectionRows(UUID eventId) {
        return jdbc.queryForObject(
                "select count(*) from event_ticket_type_projection where event_id = ?",
                Integer.class, eventId);
    }

    /** Counts one aggregate's rows of one type: the container is shared and nothing rolls back. */
    private int outboxRows(UUID aggregateId, String eventType) {
        return jdbc.queryForObject(
                "select count(*) from event_outbox where aggregate_id = ? and event_type = ?",
                Integer.class, aggregateId, eventType);
    }

    /** Every event this aggregate emitted, whatever the type. */
    private int outboxRows(UUID aggregateId) {
        return jdbc.queryForObject(
                "select count(*) from event_outbox where aggregate_id = ?", Integer.class, aggregateId);
    }

    /** The column holds the KafkaEventEnvelope, so a domain field sits one level in. */
    private String payloadField(UUID aggregateId, String eventType, String field) {
        return jdbc.queryForObject(
                """
                select payload -> 'payload' ->> cast(? as text) from event_outbox
                 where aggregate_id = ? and event_type = ?
                """,
                String.class, field, aggregateId, eventType);
    }

    private String envelopeUserId(UUID aggregateId, String eventType) {
        return jdbc.queryForObject(
                "select payload ->> 'userId' from event_outbox where aggregate_id = ? and event_type = ?",
                String.class, aggregateId, eventType);
    }

    private static void assertBadRequest(ThrowingCallable call, String message) {
        assertThatThrownBy(call)
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining(message)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST));
    }

    private static void assertConflict(ThrowingCallable call, String message) {
        assertThatThrownBy(call)
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining(message)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.CONFLICT));
    }

    private static void assertNotFound(ThrowingCallable call, String message) {
        assertThatThrownBy(call)
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining(message)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.NOT_FOUND));
    }
}
