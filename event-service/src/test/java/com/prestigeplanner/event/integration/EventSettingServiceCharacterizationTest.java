package com.prestigeplanner.event.integration;

import com.prestigeplanner.event.EventServiceApplication;
import com.prestigeplanner.event.client.TicketCatalogPort;
import com.prestigeplanner.event.dto.response.EventSettingResponse;
import com.prestigeplanner.event.service.EventSettingService;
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

import java.lang.reflect.Field;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Characterization tests for the settings slice - the safety net for moving the settings logic out
 * of {@code EventApplicationService} into {@code EventSettingServiceImpl}.
 *
 * <p>Assertions go through {@link EventSettingService} only.
 *
 * <p>This is the only slice in the service whose table is seeded by a migration: V2 inserts five
 * event-namespace policy settings, so {@code findAll} is never empty here and every assertion about
 * it is written against the seeded keys rather than a full list - tests in this class share one
 * container, nothing rolls back between them, and each test may leave rows of its own behind.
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
class EventSettingServiceCharacterizationTest {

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

    @Autowired EventSettingService settings;

    /** Read the table directly: the response hides two of the five columns. */
    @Autowired JdbcTemplate jdbc;

    private static final String NAMESPACE = "Only event namespace settings are owned here";
    private static final String VALUE_REQUIRED = "settingValue is required";

    @Test
    void findAllReturnsTheSeededPolicySettingsInKeyOrder() {
        List<EventSettingResponse> all = settings.findAll();

        // Seeded by V2__event_policy_settings.sql, so they are present before any test writes.
        assertThat(all)
                .extracting(EventSettingResponse::getSettingKey)
                .contains(
                        "event.approvalRequired",
                        "event.defaultTimezone",
                        "event.maxAttendeesPolicy",
                        "event.registrationDeadlinePolicy",
                        "event.salesPauseAllowed");
        // Ordered by key - the repository asks for Sort.by("key").
        assertThat(all).extracting(EventSettingResponse::getSettingKey).isSorted();

        assertThat(all)
                .filteredOn(setting -> "event.approvalRequired".equals(setting.getSettingKey()))
                .singleElement()
                .satisfies(setting -> {
                    assertThat(setting.getSettingValue()).isEqualTo("true");
                    assertThat(setting.getValueType()).isEqualTo("boolean");
                });
    }

    @Test
    void saveWritesTheValueTheTypeAndTheAuditColumns() {
        UUID admin = UUID.randomUUID();
        String key = "event.defaultCity";

        settings.save(admin, key, "Bangkok", "string");

        assertThat(settings.findAll())
                .filteredOn(setting -> key.equals(setting.getSettingKey()))
                .singleElement()
                .satisfies(setting -> {
                    assertThat(setting.getSettingValue()).isEqualTo("Bangkok");
                    assertThat(setting.getValueType()).isEqualTo("string");
                });

        // updated_by and updated_at are written even though the response cannot show them.
        assertThat(jdbc.queryForMap("select * from event_settings where setting_key = ?", key))
                .containsEntry("setting_value", "Bangkok")
                .containsEntry("value_type", "string")
                .containsEntry("updated_by", admin);
        assertThat(updatedAt(key)).isNotNull();
    }

    @Test
    void saveUpdatesAnExistingKeyInsteadOfAddingASecondRow() {
        UUID admin = UUID.randomUUID();
        UUID laterAdmin = UUID.randomUUID();
        String key = "event.maxAttendeesPolicy";

        settings.save(admin, key, "100", "number");
        Instant first = updatedAt(key);
        settings.save(laterAdmin, key, "250", "number");

        // The key is the primary key, so the second save is an update - not a second row.
        assertThat(rowCount(key)).isEqualTo(1);
        assertThat(jdbc.queryForMap("select * from event_settings where setting_key = ?", key))
                .containsEntry("setting_value", "250")
                .containsEntry("updated_by", laterAdmin);
        assertThat(updatedAt(key)).isAfterOrEqualTo(first);
    }

    @Test
    void theResponseCarriesOnlyTheKeyTheValueAndTheType() {
        // The repository reads all five columns into its map; the service mapper copies three.
        // So when and by whom a setting was last changed is stored but never reaches the API.
        assertThat(EventSettingResponse.class.getDeclaredFields())
                .extracting(Field::getName)
                .containsExactlyInAnyOrder("settingKey", "settingValue", "valueType");
    }

    @Test
    void saveRejectsAKeyOutsideTheEventNamespaceAndChecksItBeforeTheValue() {
        UUID admin = UUID.randomUUID();
        String outside = "core.defaultCurrency";

        assertBadRequest(() -> settings.save(admin, outside, "THB", "string"), NAMESPACE);
        assertBadRequest(() -> settings.save(admin, null, "THB", "string"), NAMESPACE);
        // startsWith is case sensitive, so the namespace spelled differently is refused.
        assertBadRequest(() -> settings.save(admin, "Event.defaultCity", "Bangkok", "string"), NAMESPACE);

        // The key check runs first, so a request wrong in both ways reports the key.
        assertBadRequest(() -> settings.save(admin, outside, null, "string"), NAMESPACE);

        assertThat(rowCount(outside)).isZero();
    }

    @Test
    void saveRejectsANullValueButAcceptsAnEmptyOrUncoercedOne() {
        UUID admin = UUID.randomUUID();
        // A key of this test's own: writing a seeded key here would move the value the ordering
        // test asserts, and JUnit does not promise to run these methods in source order.
        String key = "event.valueCoercionProbe";

        assertBadRequest(() -> settings.save(admin, key, null, "boolean"), VALUE_REQUIRED);

        // Empty is not null, so it is written through - and value_type is only a label: nothing
        // parses the value against it, so a boolean setting happily holds "notabool".
        settings.save(admin, key, "", "boolean");
        assertThat(jdbc.queryForObject(
                "select setting_value from event_settings where setting_key = ?", String.class, key)).isEmpty();

        settings.save(admin, key, "notabool", "boolean");
        assertThat(jdbc.queryForObject(
                "select setting_value from event_settings where setting_key = ?", String.class, key))
                .isEqualTo("notabool");
    }

    @Test
    void saveDefaultsTheValueTypeToStringAndAcceptsAKeyThatIsOnlyTheNamespace() {
        UUID admin = UUID.randomUUID();
        String key = "event.valueTypeDefaultProbe";

        settings.save(admin, key, "false", null);
        assertThat(settings.findAll())
                .filteredOn(setting -> key.equals(setting.getSettingKey()))
                .singleElement()
                .satisfies(setting -> assertThat(setting.getValueType()).isEqualTo("string"));

        // Pinned as-is: the guard is startsWith("event.") and nothing more, so the bare prefix is
        // a well-formed key and gets a row of its own.
        settings.save(admin, "event.", "orphan", "string");
        assertThat(rowCount("event.")).isEqualTo(1);
    }

    @Test
    void saveFailsAtTheDatabaseOnlyWhenTheKeyOrTheTypeOutgrowsItsColumn() {
        // Neither length is checked in code: setting_key is VARCHAR(200) and value_type is
        // VARCHAR(30), so both surface as a data-integrity failure - a 5xx, not a 400.
        UUID admin = UUID.randomUUID();

        assertThatThrownBy(() -> settings.save(admin, "event." + "x".repeat(200), "value", "string"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> settings.save(admin, "event.defaultCity", "Bangkok", "t".repeat(31)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // ------------------------------------------------------------------ fixtures

    private int rowCount(String key) {
        return jdbc.queryForObject(
                "select count(*) from event_settings where setting_key = ?", Integer.class, key);
    }

    private Instant updatedAt(String key) {
        Timestamp stamp = jdbc.queryForObject(
                "select updated_at from event_settings where setting_key = ?", Timestamp.class, key);
        return stamp == null ? null : stamp.toInstant();
    }

    private static void assertBadRequest(ThrowingCallable call, String message) {
        assertThatThrownBy(call)
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining(message)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST));
    }
}
