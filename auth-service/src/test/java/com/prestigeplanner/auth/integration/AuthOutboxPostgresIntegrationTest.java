package com.prestigeplanner.auth.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.auth.entity.AuthOutboxEvent;
import com.prestigeplanner.auth.entity.Credential;
import com.prestigeplanner.auth.repository.AuthOutboxRepository;
import com.prestigeplanner.auth.repository.CredentialRepository;
import com.prestigeplanner.auth.repository.SecuritySettingRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
@DataJpaTest(properties = {
        "spring.flyway.enabled=true",
        "spring.flyway.locations=classpath:db/migration",
        "spring.jpa.hibernate.ddl-auto=validate"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class AuthOutboxPostgresIntegrationTest {
    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("auth_db")
            .withUsername("auth_owner")
            .withPassword("auth_password");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.flyway.url", postgres::getJdbcUrl);
        registry.add("spring.flyway.user", postgres::getUsername);
        registry.add("spring.flyway.password", postgres::getPassword);
    }

    @Autowired AuthOutboxRepository outbox;
    @Autowired CredentialRepository credentials;
    @Autowired SecuritySettingRepository securitySettings;
    @Autowired PlatformTransactionManager transactionManager;

    @Test
    void securitySettingsAreOwnedByAuthSchema() {
        UUID updatedBy = UUID.randomUUID();
        securitySettings.save(com.prestigeplanner.auth.entity.SecuritySetting.builder()
                .key("security.sessionTimeout")
                .value("30")
                .updatedBy(updatedBy)
                .build());

        assertThat(securitySettings.findById("security.sessionTimeout"))
                .get()
                .extracting("value", "updatedBy")
                .containsExactly("30", updatedBy);
    }

    @Test
    void claimAndRetryLifecycleTracksOwnershipAttemptsAndErrors() {
        AuthOutboxEvent event = appendEvent();

        List<AuthOutboxEvent> claimed = outbox.claimBatch(
                "publisher-1", 10, Instant.now().minusSeconds(1), 50);
        assertThat(claimed).extracting(AuthOutboxEvent::getEventId).containsExactly(event.getEventId());
        assertThat(claimed.get(0).getClaimedBy()).isEqualTo("publisher-1");

        assertThat(outbox.recordFailure(event.getEventId(), "publisher-1", "broker unavailable")).isEqualTo(1);
        AuthOutboxEvent failed = outbox.findById(event.getEventId()).orElseThrow();
        assertThat(failed.getAttempts()).isEqualTo(1);
        assertThat(failed.getLastError()).isEqualTo("broker unavailable");
        assertThat(failed.getClaimedBy()).isNull();

        assertThat(outbox.claimBatch("publisher-1", 10, Instant.now().minusSeconds(1), 50)).hasSize(1);
        assertThat(outbox.markPublished(event.getEventId(), "publisher-1")).isEqualTo(1);
        AuthOutboxEvent published = outbox.findById(event.getEventId()).orElseThrow();
        assertThat(published.getPublishedAt()).isNotNull();
        assertThat(published.getAttempts()).isEqualTo(2);
        assertThat(published.getLastError()).isNull();
        assertThat(published.getClaimedBy()).isNull();
    }

    @Test
    void concurrentPublishersDoNotClaimTheSameEvent() throws Exception {
        AuthOutboxEvent event = appendEvent();
        CyclicBarrier start = new CyclicBarrier(2);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> {
                start.await();
                return outbox.claimBatch("publisher-1", 10, Instant.now().minusSeconds(1), 50);
            });
            var second = executor.submit(() -> {
                start.await();
                return outbox.claimBatch("publisher-2", 10, Instant.now().minusSeconds(1), 50);
            });

            List<AuthOutboxEvent> firstClaim = first.get();
            List<AuthOutboxEvent> secondClaim = second.get();
            assertThat(firstClaim.size() + secondClaim.size()).isEqualTo(1);
            assertThat(List.of(firstClaim, secondClaim).stream()
                    .flatMap(List::stream)
                    .map(AuthOutboxEvent::getEventId))
                    .containsExactly(event.getEventId());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void staleClaimCanBeReclaimedByAnotherPublisher() {
        AuthOutboxEvent event = appendEvent();
        assertThat(outbox.claimBatch("dead-publisher", 10, Instant.now().minusSeconds(1), 50)).hasSize(1);

        List<AuthOutboxEvent> reclaimed = outbox.claimBatch(
                "publisher-2", 10, Instant.now().plusSeconds(1), 50);
        assertThat(reclaimed).hasSize(1);
        assertThat(reclaimed.get(0).getEventId()).isEqualTo(event.getEventId());
        assertThat(reclaimed.get(0).getClaimedBy()).isEqualTo("publisher-2");
    }

    @Test
    void domainAndOutboxWritesRollBackTogether() {
        UUID userId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();

        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            credentials.save(
                    new Credential(
                            userId, "rollback@example.test", "hash", "ATTENDEE", false, true, null));
            outbox.append(eventId, "UserRegistered", userId, payload(eventId, "UserRegistered"));
            throw new IllegalStateException("force rollback");
        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("force rollback");

        assertThat(credentials.findById(userId)).isEmpty();
        assertThat(outbox.findById(eventId)).isEmpty();
    }

    @Test
    void credentialRoundTripsTheCachedFullName() {
        UUID userId = UUID.randomUUID();
        credentials.save(
                new Credential(
                        userId, "named@example.test", "hash", "ATTENDEE", false, true, "Nguyễn An"));

        assertThat(credentials.findById(userId).orElseThrow().getFullName()).isEqualTo("Nguyễn An");
    }

    @Test
    void writeBackReplacesTheCachedName() {
        UUID userId = UUID.randomUUID();
        credentials.save(
                new Credential(userId, "rename@example.test", "hash", "ATTENDEE", true, true, null));

        // The @Modifying update runs in its own transaction (hence @Transactional on the method), so
        // read it back through a fresh findById rather than a cached entity.
        credentials.fullName(userId, "Tên Mới");

        assertThat(credentials.findById(userId).orElseThrow().getFullName()).isEqualTo("Tên Mới");
    }

    private AuthOutboxEvent appendEvent() {
        UUID eventId = UUID.randomUUID();
        UUID aggregateId = UUID.randomUUID();
        outbox.append(eventId, "UserRegistered", aggregateId, payload(eventId, "UserRegistered"));
        return outbox.findById(eventId).orElseThrow();
    }

    private static String payload(UUID eventId, String eventType) {
        return new ObjectMapper().createObjectNode()
                .put("eventId", eventId.toString())
                .put("eventType", eventType)
                .put("aggregateId", UUID.randomUUID().toString())
                .toString();
    }
}
