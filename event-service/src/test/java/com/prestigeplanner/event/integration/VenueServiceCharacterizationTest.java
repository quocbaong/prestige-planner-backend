package com.prestigeplanner.event.integration;

import com.prestigeplanner.event.EventServiceApplication;
import com.prestigeplanner.event.client.TicketCatalogPort;
import com.prestigeplanner.event.dto.request.VenueRequest;
import com.prestigeplanner.event.dto.response.VenueResponse;
import com.prestigeplanner.event.repository.VenueRepository;
import com.prestigeplanner.event.service.VenueService;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Characterization tests for the venue slice.
 *
 * <p>They pin the behaviour of {@link VenueService} as it is today so the god-class
 * extraction can be proven behaviour-preserving: the venue logic moves out of
 * {@code EventApplicationService} into {@code VenueServiceImpl}, and these tests must stay
 * green without a single edit. That is why they assert through the {@code VenueService}
 * interface and never through {@code EventApplicationService} - the interface is the
 * contract that survives the move, the class behind it is what changes.
 *
 * <p>A characterization test records what the code does, not what it should do. Where
 * today's behaviour looks like a defect (see {@link #updateAppliesNoValidation()}), it is
 * pinned as-is and labelled, because silently "fixing" it during a refactor is the one
 * thing a refactor must never do.
 *
 * <p>Each test works under its own random owner id, so tests neither see nor clean up after
 * one another and the class needs no {@code @Transactional} rollback.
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
class VenueServiceCharacterizationTest {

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

    /** Field name matches the existing harness on purpose: same context key, same container. */
    @MockBean TicketCatalogPort ticketCatalog;

    /** The facade the HTTP layer talks to - the contract that has to survive the refactor. */
    @Autowired VenueService venues;

    /** Read the table directly, to tell "stored" apart from "echoed back by the mapper". */
    @Autowired VenueRepository venueRepository;

    private static final String VALIDATION_MESSAGE =
            "Venue name, address, city and positive capacity are required";

    @Test
    void createCopiesEveryFieldAndStampsBothTimestamps() {
        UUID owner = UUID.randomUUID();

        VenueResponse created = venues.create(owner, request("Grand Hall", "12 Sukhumvit Rd", "Bangkok", 500));

        assertThat(created.getId()).isNotNull();
        assertThat(created.getName()).isEqualTo("Grand Hall");
        assertThat(created.getAddress()).isEqualTo("12 Sukhumvit Rd");
        assertThat(created.getCity()).isEqualTo("Bangkok");
        assertThat(created.getCapacity()).isEqualTo(500);
        assertThat(created.getImageUrl()).isEqualTo("https://cdn.example/venue.png");
        assertThat(created.getCreatedAt()).isNotNull();
        assertThat(created.getUpdatedAt()).isNotNull();

        // The row reached the database, and it is owned by the caller - not just mapped back.
        var stored = venueRepository.findByIdAndOrganizerId(created.getId(), owner).orElseThrow();
        assertThat(stored.getName()).isEqualTo("Grand Hall");
        assertThat(stored.getOrganizerId()).isEqualTo(owner);
        assertThat(stored.getCapacity()).isEqualTo(500);
    }

    @Test
    void createRejectsBlankIdentityFieldsAndNonPositiveCapacity() {
        UUID owner = UUID.randomUUID();

        // Whitespace-only counts as missing: the guard uses isBlank(), not isEmpty().
        assertBadRequest(() -> venues.create(owner, request(null, "12 Sukhumvit Rd", "Bangkok", 100)));
        assertBadRequest(() -> venues.create(owner, request("   ", "12 Sukhumvit Rd", "Bangkok", 100)));
        assertBadRequest(() -> venues.create(owner, request("Grand Hall", null, "Bangkok", 100)));
        assertBadRequest(() -> venues.create(owner, request("Grand Hall", "  ", "Bangkok", 100)));
        assertBadRequest(() -> venues.create(owner, request("Grand Hall", "12 Sukhumvit Rd", null, 100)));
        assertBadRequest(() -> venues.create(owner, request("Grand Hall", "12 Sukhumvit Rd", " ", 100)));
        assertBadRequest(() -> venues.create(owner, request("Grand Hall", "12 Sukhumvit Rd", "Bangkok", null)));
        assertBadRequest(() -> venues.create(owner, request("Grand Hall", "12 Sukhumvit Rd", "Bangkok", 0)));
        assertBadRequest(() -> venues.create(owner, request("Grand Hall", "12 Sukhumvit Rd", "Bangkok", -1)));

        // A rejected create leaves nothing behind - the guard runs before the insert.
        assertThat(venueRepository.findByOrganizerIdOrderByNameAsc(owner)).isEmpty();
    }

    @Test
    void findAllReturnsOnlyTheCallersVenuesSortedByName() {
        UUID owner = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();

        VenueResponse zeta = venues.create(owner, request("Zeta Hall", "1 First St", "Bangkok", 10));
        VenueResponse alpha = venues.create(owner, request("Alpha Hall", "2 Second St", "Chiang Mai", 20));
        venues.create(stranger, request("Stranger Hall", "3 Third St", "Phuket", 30));

        assertThat(venues.findAll(owner))
                .extracting(VenueResponse::getId)
                .containsExactly(alpha.getId(), zeta.getId());
        assertThat(venues.findAll(stranger)).hasSize(1);
        assertThat(venues.findAll(UUID.randomUUID())).isEmpty();
    }

    @Test
    void updateTreatsNullFieldsAsLeaveUnchanged() {
        UUID owner = UUID.randomUUID();
        VenueResponse created = venues.create(owner, request("Grand Hall", "12 Sukhumvit Rd", "Bangkok", 500));

        // Only the name is supplied; the repository copies non-null fields only.
        VenueRequest patch = new VenueRequest();
        patch.setName("Grand Hall Renamed");
        VenueResponse updated = venues.update(created.getId(), owner, patch);

        assertThat(updated.getId()).isEqualTo(created.getId());
        assertThat(updated.getName()).isEqualTo("Grand Hall Renamed");
        assertThat(updated.getAddress()).isEqualTo("12 Sukhumvit Rd");
        assertThat(updated.getCity()).isEqualTo("Bangkok");
        assertThat(updated.getCapacity()).isEqualTo(500);
        assertThat(updated.getImageUrl()).isEqualTo("https://cdn.example/venue.png");
        assertThat(updated.getCreatedAt()).isEqualTo(created.getCreatedAt());
        // Refresh, never rewind. Not asserted as strictly-after: two Instant.now() calls can
        // land inside the same microsecond that timestamptz stores.
        assertThat(updated.getUpdatedAt()).isAfterOrEqualTo(created.getUpdatedAt());
    }

    @Test
    void updateAppliesNoValidation() {
        // KNOWN DEFECT, pinned deliberately. createVenue() guards blank name/address/city and
        // a non-positive capacity; updateVenue() checks nothing but existence, so a PATCH
        // writes values a POST would have refused. The extraction must carry this over
        // unchanged - tightening it is a decision for the tracker, not for a refactor.
        UUID owner = UUID.randomUUID();
        VenueResponse created = venues.create(owner, request("Grand Hall", "12 Sukhumvit Rd", "Bangkok", 500));

        VenueResponse updated =
                venues.update(created.getId(), owner, request("   ", "12 Sukhumvit Rd", "Bangkok", -5));

        assertThat(updated.getName()).isEqualTo("   ");
        assertThat(updated.getCapacity()).isEqualTo(-5);
        assertThat(venueRepository.findByIdAndOrganizerId(created.getId(), owner).orElseThrow().getCapacity())
                .isEqualTo(-5);
    }

    @Test
    void unknownAndForeignVenueIdsAreBothNotFound() {
        UUID owner = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        VenueResponse created = venues.create(owner, request("Grand Hall", "12 Sukhumvit Rd", "Bangkok", 500));

        // A stranger's id must not be distinguishable from an id that does not exist.
        assertNotFound(() -> venues.update(UUID.randomUUID(), owner, request("X", "1 First St", "Bangkok", 1)));
        assertNotFound(() -> venues.update(created.getId(), stranger, request("X", "1 First St", "Bangkok", 1)));
        assertNotFound(() -> venues.delete(created.getId(), stranger));
    }

    @Test
    void deleteRemovesTheVenueAndIsOwnerScoped() {
        UUID owner = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        VenueResponse mine = venues.create(owner, request("Grand Hall", "12 Sukhumvit Rd", "Bangkok", 500));
        VenueResponse theirs = venues.create(stranger, request("Other Hall", "3 Third St", "Phuket", 30));

        venues.delete(mine.getId(), owner);

        assertThat(venues.findAll(owner)).isEmpty();
        assertThat(venueRepository.findById(mine.getId())).isEmpty();
        // Deleting is scoped: the other owner's venue is untouched.
        assertThat(venueRepository.findById(theirs.getId())).isPresent();
        assertNotFound(() -> venues.delete(mine.getId(), owner));
    }

    private static VenueRequest request(String name, String address, String city, Integer capacity) {
        return new VenueRequest(name, address, city, "https://cdn.example/venue.png", capacity);
    }

    private static void assertBadRequest(ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining(VALIDATION_MESSAGE)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST));
    }

    private static void assertNotFound(ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Venue not found with id:")
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.NOT_FOUND));
    }
}
