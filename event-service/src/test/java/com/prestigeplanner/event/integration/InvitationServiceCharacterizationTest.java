package com.prestigeplanner.event.integration;

import com.prestigeplanner.event.EventServiceApplication;
import com.prestigeplanner.event.client.TicketCatalogPort;
import com.prestigeplanner.event.dto.request.InvitationRequest;
import com.prestigeplanner.event.dto.response.InvitationResponse;
import com.prestigeplanner.event.service.InvitationService;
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
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Characterization tests for the invitation slice - the safety net for moving the invitation
 * logic out of {@code EventApplicationService} into {@code InvitationServiceImpl}.
 *
 * <p>Assertions go through {@link InvitationService} only.
 *
 * <p>Two properties of this slice shape the tests below. Invitations are de-duplicated by address
 * rather than by spelling - padding is trimmed and case is ignored - so a request may return fewer
 * invitations than it asked for and a repeat request returns nothing at all, silence, not an error.
 * And {@code created_at} comes from PostgreSQL's {@code NOW()}, which is the transaction start
 * time, so invitations made in one batch all share a timestamp; ordering is only pinned across
 * separate calls.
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
class InvitationServiceCharacterizationTest {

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

    @Autowired InvitationService invitations;

    /** Fixture plumbing and direct reads, so "stored" is proved separately from "mapped back". */
    @Autowired JdbcTemplate jdbc;

    private static final String EMAILS_REQUIRED = "At least one invitation email is required";
    private static final String INVITATION_MISSING = "Invitation not found";
    private static final String EVENT_MISSING = "Event not found with id:";
    private static final String TITLE = "Gala Night";

    @Test
    void createStoresOneInvitationPerEmailAndJoinsTheEventTitle() {
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);

        List<InvitationResponse> created = invitations.create(eventId, owner, request("ada@example.com"));

        assertThat(created).hasSize(1);
        InvitationResponse invitation = created.getFirst();
        assertThat(invitation.getId()).isNotNull();
        assertThat(invitation.getEventId()).isEqualTo(eventId);
        // event_title is not a column on invitations - it is joined from events on every read.
        assertThat(invitation.getEventTitle()).isEqualTo(TITLE);
        assertThat(invitation.getEmail()).isEqualTo("ada@example.com");
        assertThat(invitation.getStatus()).isEqualTo("PENDING");
        assertThat(invitation.getToken()).isNotBlank();
        // sent_at and created_at are column defaults, so they are already set on insert.
        assertThat(invitation.getSentAt()).isNotNull();
        assertThat(invitation.getCreatedAt()).isNotNull();
        assertThat(invitation.getRespondedAt()).isNull();

        // Creating writes one outbox row for this invitation. Nothing here asserts the envelope;
        // the count is here so a refactor that drops the emit is caught.
        assertThat(outboxRows(invitation.getId(), "invitation.created")).isEqualTo(1);
    }

    @Test
    void createSkipsDuplicatesWithinTheRequestAndAgainstExistingRows() {
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);

        // The same address twice in one request yields one invitation, not two and not an error.
        List<InvitationResponse> first =
                invitations.create(eventId, owner, request("ada@example.com", "ada@example.com", "grace@example.com"));
        assertThat(first).extracting(InvitationResponse::getEmail)
                .containsExactlyInAnyOrder("ada@example.com", "grace@example.com");

        // Each new invitation got an outbox row of its own.
        assertThat(first).allSatisfy(
                invitation -> assertThat(outboxRows(invitation.getId(), "invitation.created")).isEqualTo(1));

        // Asking again for an address that already has an invitation quietly does nothing and
        // reports nothing back - the caller cannot tell this apart from a successful no-op.
        assertThat(invitations.create(eventId, owner, request("ada@example.com"))).isEmpty();

        assertThat(invitations.findByEvent(eventId, owner)).hasSize(2);
    }

    @Test
    void createTreatsAddressesDifferingOnlyInCaseAsTheSameInvitee() {
        // The address is the identity, and an address is not case-sensitive, so the second spelling
        // does not get an invitation of its own. Only the comparison is normalised: the row keeps
        // the spelling it was first given, which is what the display and the envelope carry.
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);

        InvitationResponse first = invitations.create(eventId, owner, request("Ada@Example.com")).getFirst();
        List<InvitationResponse> second = invitations.create(eventId, owner, request("ada@example.com"));

        assertThat(second).isEmpty();
        assertThat(invitations.findByEvent(eventId, owner)).hasSize(1);
        assertThat(first.getEmail()).isEqualTo("Ada@Example.com");
        assertThat(jdbc.queryForObject(
                "select email from invitations where id = ?", String.class, first.getId()))
                .isEqualTo("Ada@Example.com");
    }

    @Test
    void createDedupesWithinOneRequestByAddressNotBySpelling() {
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);

        List<InvitationResponse> created = invitations.create(
                eventId, owner, request("Ada@Example.com", "ada@example.com", "ADA@EXAMPLE.COM"));

        // The first spelling in the list wins: the later ones are dropped, not created, so they
        // never reach the response or an invitation.created envelope of their own.
        assertThat(created).extracting(InvitationResponse::getEmail).containsExactly("Ada@Example.com");
        assertThat(invitations.findByEvent(eventId, owner)).hasSize(1);
        assertThat(outboxRows(created.getFirst().getId(), "invitation.created")).isEqualTo(1);
    }

    @Test
    void createTrimsPaddingBeforeComparingAndBeforeStoring() {
        // Padding is not part of an address, so it is dropped on the way in - which keeps the row
        // free of stray whitespace and makes the padded spelling collide with the plain one.
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);

        InvitationResponse first = invitations.create(eventId, owner, request("  ada@example.com  ")).getFirst();

        assertThat(first.getEmail()).isEqualTo("ada@example.com");
        assertThat(invitations.create(eventId, owner, request("ada@example.com"))).isEmpty();
        assertThat(invitations.findByEvent(eventId, owner)).hasSize(1);
    }

    @Test
    void createRejectsAMissingOrEmptyEmailListButChecksTheOwnerFirst() {
        UUID owner = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        UUID eventId = draftEvent(owner);

        assertBadRequest(() -> invitations.create(eventId, owner, request()), EMAILS_REQUIRED);
        assertBadRequest(() -> invitations.create(eventId, owner, new InvitationRequest(null)), EMAILS_REQUIRED);

        // The owner check runs before the email check, so a foreign caller is told the event is
        // missing rather than being told how the payload is malformed.
        assertNotFound(() -> invitations.create(eventId, stranger, request()), EVENT_MISSING);

        assertThat(invitations.findByEvent(eventId, owner)).isEmpty();
    }

    @Test
    void createStoresAMalformedAddressBecauseFormatValidationIsWebLayerOnly() {
        // Pinned as-is: @Email on InvitationRequest.emails is enforced by the controller's
        // @Valid. A direct service call skips it and the string is written to the column.
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);

        List<InvitationResponse> created = invitations.create(eventId, owner, request("not-an-email"));

        assertThat(created).extracting(InvitationResponse::getEmail).containsExactly("not-an-email");
    }

    @Test
    void createRefusesAnAddressLongerThanTheColumnOnlyAtTheDatabaseLevel() {
        // Pinned as-is: email is VARCHAR(255) and no code checks its length, so an over-long
        // address surfaces as a data-integrity failure - a 5xx, not a 400.
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);

        String tooLong = "x".repeat(250) + "@example.com";
        assertThatThrownBy(() -> invitations.create(eventId, owner, request(tooLong)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void findByEventReturnsNewestFirstAndStaysScopedToItsEvent() {
        UUID owner = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        UUID eventId = draftEvent(owner);
        UUID otherEventId = draftEvent(owner);

        // Separate calls, so each gets its own transaction - and therefore its own created_at.
        InvitationResponse older = invitations.create(eventId, owner, request("ada@example.com")).getFirst();
        InvitationResponse newer = invitations.create(eventId, owner, request("grace@example.com")).getFirst();
        invitations.create(otherEventId, owner, request("alan@example.com"));

        assertThat(invitations.findByEvent(eventId, owner))
                .extracting(InvitationResponse::getId)
                .containsExactly(newer.getId(), older.getId());
        assertThat(invitations.findByEvent(otherEventId, owner))
                .extracting(InvitationResponse::getEmail)
                .containsExactly("alan@example.com");
        assertNotFound(() -> invitations.findByEvent(eventId, stranger), EVENT_MISSING);
    }

    @Test
    void acceptFlipsTheInvitationToAcceptedExactlyOnce() {
        UUID owner = UUID.randomUUID();
        UUID eventId = draftEvent(owner);
        InvitationResponse pending = invitations.create(eventId, owner, request("ada@example.com")).getFirst();

        // The message carries no id, unlike every other not-found in this service.
        assertNotFound(() -> invitations.accept("no-such-token"), INVITATION_MISSING);

        InvitationResponse accepted = invitations.accept(pending.getToken());

        assertThat(accepted.getId()).isEqualTo(pending.getId());
        assertThat(accepted.getStatus()).isEqualTo("ACCEPTED");
        assertThat(accepted.getRespondedAt()).isNotNull();
        assertThat(jdbc.queryForObject("select status from invitations where token = ?", String.class,
                pending.getToken())).isEqualTo("ACCEPTED");

        // Accepting again is a no-op: the status is already ACCEPTED, so responded_at keeps the
        // first acceptance's value and a repeat visit cannot look like a fresh response.
        InvitationResponse again = invitations.accept(pending.getToken());
        assertThat(again.getRespondedAt()).isEqualTo(accepted.getRespondedAt());

        // The asymmetry with create: accepting emits nothing for this invitation, so nothing
        // downstream can react to an invitation being accepted.
        assertThat(outboxRows(pending.getId(), "invitation.accepted")).isZero();
    }

    // ------------------------------------------------------------------ fixtures

    private static InvitationRequest request(String... emails) {
        return new InvitationRequest(List.of(emails));
    }

    /** Counts outbox rows for one aggregate: the container is shared by every test in this class
     * and nothing rolls back between them, so a table-wide count would accumulate. */
    private int outboxRows(UUID aggregateId, String eventType) {
        return jdbc.queryForObject(
                "select count(*) from event_outbox where aggregate_id = ? and event_type = ?",
                Integer.class, aggregateId, eventType);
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
                TITLE,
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
