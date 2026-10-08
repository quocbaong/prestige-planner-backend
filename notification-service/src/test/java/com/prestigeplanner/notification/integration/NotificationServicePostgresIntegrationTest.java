package com.prestigeplanner.notification.integration;

import com.prestigeplanner.notification.NotificationServiceApplication;
import com.prestigeplanner.notification.dto.InternalEventRequest;
import com.prestigeplanner.notification.repository.InboxEventRepository;
import com.prestigeplanner.notification.repository.NotificationSettingRepository;
import com.prestigeplanner.notification.service.EmailDeliveryService;
import com.prestigeplanner.notification.service.NotificationEventService;
import com.prestigeplanner.notification.service.OtpChallengeService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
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

import java.time.Instant;
import java.sql.Timestamp;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(classes = NotificationServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.kafka.listener.auto-startup=false",
                "prestigeplanner.notification.legacy-domain-topic-consumer-enabled=false",
                "spring.flyway.enabled=true",
                "spring.jpa.hibernate.ddl-auto=validate"
        })
@ActiveProfiles("test")
class NotificationServicePostgresIntegrationTest {
    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("notification_db").withUsername("notification_owner").withPassword("notification_password");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.flyway.url", postgres::getJdbcUrl);
        registry.add("spring.flyway.user", postgres::getUsername);
        registry.add("spring.flyway.password", postgres::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired InboxEventRepository inboxEvents;
    @Autowired NotificationSettingRepository settings;
    @Autowired NotificationEventService events;
    @Autowired OtpChallengeService otpChallenges;
    @MockBean EmailDeliveryService emails;

    /** Read from the same property the service reads, so this test cannot drift from the config. */
    @Value("${prestigeplanner.notification.otp.max-attempts}")
    int maxAttempts;

    @Test
    void flywayCreatesNotificationOwnedSchemaAndPreservesLegacyStatePayload() {
        // One per migration in src/main/resources/db/migration; bump when one is added.
        assertThat(jdbc.queryForObject("select count(*) from flyway_schema_history where success=true", Integer.class))
                .isEqualTo(5);
        assertThat(jdbc.queryForObject("select count(*) from information_schema.table_constraints where table_schema='public' and constraint_type='FOREIGN KEY'", Integer.class))
                .isZero();

        UUID notificationId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Timestamp createdAt = Timestamp.from(Instant.parse("2026-08-26T01:02:03Z"));
        jdbc.update("""
                insert into notifications(id,user_id,type,title,body,data,is_read,read_at,created_at)
                values(?,?,?,?,?,cast(? as jsonb),?,?,?)
                """, notificationId, userId, "BROADCAST", "Legacy", "Body",
                "{\"legacy\":true,\"count\":2}", true, createdAt, createdAt);

        assertThat(jdbc.queryForObject("select id from notifications where id=?", UUID.class, notificationId)).isEqualTo(notificationId);
        assertThat(jdbc.queryForObject("select is_read from notifications where id=?", Boolean.class, notificationId)).isTrue();
        assertThat(jdbc.queryForObject("select data->>'legacy' from notifications where id=?", String.class, notificationId)).isEqualTo("true");
    }

    @Test
    void inboxAndRuntimeUniqueKeysMakeRerunAndDuplicateDeliverySafe() {
        UUID eventId = UUID.randomUUID();
        assertThat(inboxEvents.insertIfAbsent(eventId, "registration.confirmed", "corr")).isEqualTo(1);
        assertThat(inboxEvents.insertIfAbsent(eventId, "registration.confirmed", "corr")).isEqualTo(0);
        assertThat(inboxEvents.incrementDelivery(eventId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select delivery_count from notification_inbox where event_id=?", Integer.class, eventId)).isEqualTo(2);

        UUID userId = UUID.randomUUID();
        jdbc.update("insert into notifications(id,user_id,type,title,body,is_read,created_at,source_event_id) values(?,?,?,?,?,?,?,?)",
                UUID.randomUUID(), userId, "TICKET_CONFIRMED", "Confirmed", "Body", false, Timestamp.from(Instant.now()), eventId);
        assertThatThrownBy(() -> jdbc.update("insert into notifications(id,user_id,type,title,body,is_read,created_at,source_event_id) values(?,?,?,?,?,?,?,?)",
                UUID.randomUUID(), userId, "TICKET_CONFIRMED", "Confirmed", "Body", false, Timestamp.from(Instant.now()), eventId))
                .isInstanceOf(DataIntegrityViolationException.class);

        UUID deliveryId = UUID.randomUUID();
        jdbc.update("insert into email_deliveries(id,dedupe_key,to_address,subject,template,payload) values(?,?,?,?,?,cast(? as jsonb))",
                deliveryId, "registration-confirmed:" + eventId, "user@example.test", "Subject", "ticket-confirmation", "{}");
        assertThatThrownBy(() -> jdbc.update("insert into email_deliveries(id,dedupe_key,to_address,subject,template,payload) values(?,?,?,?,?,cast(? as jsonb))",
                UUID.randomUUID(), "registration-confirmed:" + eventId, "user@example.test", "Subject", "ticket-confirmation", "{}"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void sendGridFlagIsOwnedByNotificationSchema() {
        UUID updatedBy = UUID.randomUUID();
        settings.save(com.prestigeplanner.notification.entity.NotificationSetting.builder()
                .key("api.sendGridActive")
                .value("false")
                .updatedBy(updatedBy)
                .build());

        assertThat(settings.findById("api.sendGridActive"))
                .get()
                .extracting("value", "updatedBy")
                .containsExactly("false", updatedBy);
    }

    @Test
    void duplicateDeliveryThroughServiceCreatesOneSideEffectAndIncrementsDeliveryCount() {
        UUID eventId = UUID.randomUUID();
        UUID attendeeId = UUID.randomUUID();
        UUID registrationId = UUID.randomUUID();
        var request = InternalEventRequest.builder()
                .eventId(eventId)
                .eventType("registration.confirmed")
                .payload(java.util.Map.of(
                        "registrationId", registrationId.toString(),
                        "attendee", java.util.Map.of(
                                "id", attendeeId.toString(),
                                "email", "attendee@example.test",
                                "displayName", "Attendee"),
                        "event", java.util.Map.of("title", "Launch event")))
                .build();

        events.accept(request);
        events.accept(request);

        assertThat(jdbc.queryForObject("select count(*) from notification_inbox where event_id=?", Integer.class, eventId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select delivery_count from notification_inbox where event_id=?", Integer.class, eventId)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from notifications where source_event_id=?", Integer.class, eventId)).isEqualTo(1);
        org.mockito.Mockito.verify(emails).queue(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void failedNotificationSideEffectRollsBackInboxAndNotificationRows() {
        UUID eventId = UUID.randomUUID();
        UUID attendeeId = UUID.randomUUID();
        var request = InternalEventRequest.builder()
                .eventId(eventId)
                .eventType("registration.confirmed")
                .payload(java.util.Map.of(
                        "registrationId", UUID.randomUUID().toString(),
                        "attendee", java.util.Map.of(
                                "id", attendeeId.toString(),
                                "email", "attendee@example.test",
                                "displayName", "Attendee"),
                        "event", java.util.Map.of("title", "Rollback event")))
                .build();
        org.mockito.Mockito.doThrow(new IllegalStateException("email queue failed"))
                .when(emails).queue(org.mockito.ArgumentMatchers.any());

        assertThatThrownBy(() -> events.accept(request))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("email queue failed");
        assertThat(jdbc.queryForObject("select count(*) from notification_inbox where event_id=?", Integer.class, eventId)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from notifications where source_event_id=?", Integer.class, eventId)).isZero();
    }

    /**
     * Drives the rejections through the Spring proxy, not a hand-built service, because the bug this
     * pins down only exists when a transaction is involved: a rejected code throws
     * {@link ResponseStatusException}, which is unchecked, so without
     * {@code @Transactional(noRollbackFor = ResponseStatusException.class)} the increment is rolled
     * back and the counter sits at 0 forever. A unit test constructing the service directly has no
     * transaction to roll back and therefore passes either way.
     *
     * <p>The counter is read back from the database rather than from the entity, since the whole
     * point is whether the write survived the throw.
     */
    @Test
    void rejectedOtpAttemptsSurviveTheTransactionThatRejectedThem() {
        String email = "otp-lockout@example.test";
        String code = otpChallenges.mint(email, "registration", 5).orElseThrow();

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            ResponseStatusException rejected =
                    assertThrows(
                            ResponseStatusException.class,
                            () -> otpChallenges.verify(email, "registration", wrong(code), true));

            assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(attemptsStoredFor(email)).isEqualTo(attempt);
        }

        // Only reachable because the attempts above were persisted; with the counter rolled back
        // every time this call would still be a 400.
        ResponseStatusException locked =
                assertThrows(
                        ResponseStatusException.class,
                        () -> otpChallenges.verify(email, "registration", wrong(code), true));

        assertThat(locked.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(attemptsStoredFor(email)).isEqualTo(maxAttempts);
    }

    private int attemptsStoredFor(String email) {
        return jdbc.queryForObject("select attempts from otp_challenges where email=?", Integer.class, email);
    }

    /** Any code but the real one; the service never sees the plaintext, so this is all a caller has. */
    private static String wrong(String code) {
        return "000000".equals(code) ? "111111" : "000000";
    }
}
