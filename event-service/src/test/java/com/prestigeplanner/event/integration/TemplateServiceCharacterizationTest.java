package com.prestigeplanner.event.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.event.EventServiceApplication;
import com.prestigeplanner.event.client.TicketCatalogPort;
import com.prestigeplanner.event.dto.request.TemplateRequest;
import com.prestigeplanner.event.dto.response.TemplateResponse;
import com.prestigeplanner.event.entity.EventTemplate;
import com.prestigeplanner.event.repository.TemplateRepository;
import com.prestigeplanner.event.service.TemplateService;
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

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Characterization tests for the template slice - the safety net for moving the template
 * logic out of {@code EventApplicationService} into {@code TemplateServiceImpl}.
 *
 * <p>They assert through {@link TemplateService} only, because that interface is the contract
 * the extraction must preserve; the class behind it is what changes. Annotations and the
 * {@code @MockBean} field name mirror {@code VenueServiceCharacterizationTest} deliberately, so
 * Spring reuses one cached context and one Postgres container across both classes.
 *
 * <p>This slice is where the service validates least. {@code createTemplate()} guards nothing
 * itself: every rejection below comes from a database constraint through a blanket
 * {@code catch (Exception e) { throw bad("Invalid template payload"); }}. Several tests exist
 * to pin exactly where that line falls - and, more importantly, where it does not.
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
class TemplateServiceCharacterizationTest {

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

    /** Same name and type as the venue test class, so the context cache hits. */
    @MockBean TicketCatalogPort ticketCatalog;

    @Autowired TemplateService templates;

    /** Read the table directly, so "stored" is proved separately from "mapped back". */
    @Autowired TemplateRepository templateRepository;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void createCopiesEveryScalarFieldAndRoundTripsTheJsonColumns() {
        UUID owner = UUID.randomUUID();
        JsonNode ticketTypes = json("[{\"name\": \"VIP\", \"price\": 100}]");
        JsonNode schedules = json("[{\"title\": \"Doors\", \"startTime\": \"2026-10-01T18:00:00Z\"}]");
        JsonNode timelines = json("[{\"title\": \"Send invites\", \"dueDate\": \"2026-09-30T09:00:00Z\"}]");

        TemplateRequest request = new TemplateRequest();
        request.setName("Wedding Classic");
        request.setDescription("A ready-made wedding event");
        request.setCategory("MUSIC");
        request.setVenue("Grand Hall");
        request.setAddress("12 Sukhumvit Rd");
        request.setCity("Bangkok");
        request.setBannerUrl("https://cdn.example/banner.png");
        request.setTags(List.of("wedding", "classic"));
        request.setTicketTypes(ticketTypes);
        request.setSchedules(schedules);
        request.setTimelines(timelines);

        TemplateResponse created = templates.create(owner, request);

        assertThat(created.getId()).isNotNull();
        assertThat(created.getName()).isEqualTo("Wedding Classic");
        assertThat(created.getDescription()).isEqualTo("A ready-made wedding event");
        assertThat(created.getCategory()).isEqualTo("MUSIC");
        assertThat(created.getVenue()).isEqualTo("Grand Hall");
        assertThat(created.getAddress()).isEqualTo("12 Sukhumvit Rd");
        assertThat(created.getCity()).isEqualTo("Bangkok");
        assertThat(created.getBannerUrl()).isEqualTo("https://cdn.example/banner.png");
        assertThat(created.getTags()).containsExactly("wedding", "classic");
        assertThat(created.getCreatedAt()).isNotNull();
        // jsonb does not preserve key order, so this compares structure rather than stored text.
        assertThat(created.getTicketTypes()).isEqualTo(ticketTypes);
        assertThat(created.getSchedules()).isEqualTo(schedules);
        assertThat(created.getTimelines()).isEqualTo(timelines);

        EventTemplate stored = templateRepository.findById(created.getId()).orElseThrow();
        assertThat(stored.getOrganizerId()).isEqualTo(owner);
        assertThat(stored.getCategory().name()).isEqualTo("MUSIC");
        assertThat(stored.getTags()).containsExactly("wedding", "classic");
    }

    @Test
    void createAcceptsAMissingCategoryAndTagsButNeverReportsTagsAsNull() {
        UUID owner = UUID.randomUUID();

        TemplateResponse created = templates.create(owner, named("Minimal"));

        assertThat(created.getCategory()).isNull();
        assertThat(created.getTicketTypes()).isNull();
        assertThat(created.getSchedules()).isNull();
        assertThat(created.getTimelines()).isNull();
        // The request carried no tags; the mapper substitutes an empty array on the way out,
        // so a caller never has to null-check this list. The column's own default is '{}' too.
        assertThat(created.getTags()).isEmpty();
    }

    @Test
    void createRefusesANullNameOnlyBecauseTheColumnForbidsIt() {
        // The service validates nothing here. @NotBlank on TemplateRequest.name is enforced by
        // the web layer's @Valid, and a direct service call never passes through it - so the
        // database is the only guard, and it only rejects what NOT NULL rejects.
        UUID owner = UUID.randomUUID();

        TemplateRequest nullName = named(null);
        assertBadRequest(() -> templates.create(owner, nullName));

        TemplateRequest tooLong = named("x".repeat(301)); // column is VARCHAR(300)
        assertBadRequest(() -> templates.create(owner, tooLong));

        // A rejected insert leaves nothing behind: the repository call rolls back before the
        // blanket catch turns the failure into a 400.
        assertThat(templateRepository.findByOrganizerIdOrderByCreatedAtDesc(owner)).isEmpty();

        // Pinned as-is: a blank name satisfies NOT NULL, so "   " is accepted and stored.
        // Nothing between the caller and the database rejects it.
        assertThat(templates.create(owner, named("   ")).getName()).isEqualTo("   ");
    }

    @Test
    void createRefusesACategoryThatIsNotAnExactUppercaseEnumLabel() {
        // category is a free-form String on the request but an event_category enum in the
        // database, and insertTemplate() casts it without normalising case. The event slice
        // upper-cases through category()/nullableCategory(); this one does not.
        UUID owner = UUID.randomUUID();

        TemplateRequest lowerCase = named("Lower");
        lowerCase.setCategory("music");
        assertBadRequest(() -> templates.create(owner, lowerCase));

        TemplateRequest unknown = named("Unknown");
        unknown.setCategory("NOT_A_CATEGORY");
        assertBadRequest(() -> templates.create(owner, unknown));

        assertThat(templateRepository.findByOrganizerIdOrderByCreatedAtDesc(owner)).isEmpty();

        // The exact label is the one that works.
        TemplateRequest exact = named("Exact");
        exact.setCategory("MUSIC");
        assertThat(templates.create(owner, exact).getCategory()).isEqualTo("MUSIC");
    }

    @Test
    void findAllReturnsOnlyTheCallersTemplates() {
        UUID owner = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        TemplateResponse first = templates.create(owner, named("Alpha"));
        TemplateResponse second = templates.create(owner, named("Zeta"));
        templates.create(stranger, named("Stranger"));

        // The repository orders newest first, but two inserts can land in the same microsecond
        // (created_at is now(), timestamped per transaction), so only membership is asserted.
        assertThat(templates.findAll(owner))
                .extracting(TemplateResponse::getId)
                .containsExactlyInAnyOrder(first.getId(), second.getId());
        assertThat(templates.findAll(stranger)).hasSize(1);
        assertThat(templates.findAll(UUID.randomUUID())).isEmpty();
    }

    private static JsonNode json(String raw) {
        try {
            return MAPPER.readTree(raw);
        } catch (Exception ex) {
            throw new IllegalStateException("test fixture is not valid JSON: " + raw, ex);
        }
    }

    private static TemplateRequest named(String name) {
        TemplateRequest request = new TemplateRequest();
        request.setName(name);
        return request;
    }

    private static void assertBadRequest(ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Invalid template payload")
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST));
    }
}
