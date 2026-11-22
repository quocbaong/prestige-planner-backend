package com.prestigeplanner.user.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.user.dto.request.UpdateProfileRequest;
import com.prestigeplanner.user.entity.AttendeeProfile;
import com.prestigeplanner.user.entity.Feedback;
import com.prestigeplanner.user.entity.OrganizerProfile;
import com.prestigeplanner.user.entity.UserInboxEvent;
import com.prestigeplanner.user.entity.UserProfile;
import com.prestigeplanner.user.kafka.consumer.UserRegisteredConsumer;
import com.prestigeplanner.user.repository.AttendeeProfileRepository;
import com.prestigeplanner.user.repository.BrandingSettingRepository;
import com.prestigeplanner.user.repository.FeedbackRepository;
import com.prestigeplanner.user.repository.UserInboxRepository;
import com.prestigeplanner.user.repository.OrganizerProfileRepository;
import com.prestigeplanner.user.repository.UserProfileRepository;
import com.prestigeplanner.user.repository.UpgradeRequestRepository;
import com.prestigeplanner.user.repository.RoleRevocationRequestRepository;
import com.prestigeplanner.user.repository.VendorProfileRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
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
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
@org.springframework.context.annotation.Import({com.prestigeplanner.user.notification.NotificationCommandWriter.class, ObjectMapper.class})
@DataJpaTest(properties = {
        "spring.flyway.enabled=true",
        "spring.flyway.locations=classpath:db/migration",
        "spring.jpa.hibernate.ddl-auto=validate"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class UserProfilePersistenceTest {
    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("user_db")
            .withUsername("user_owner")
            .withPassword("user_password");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.flyway.url", postgres::getJdbcUrl);
        registry.add("spring.flyway.user", postgres::getUsername);
        registry.add("spring.flyway.password", postgres::getPassword);
    }

    @Autowired UserProfileRepository users;
    @Autowired AttendeeProfileRepository attendees;
    @Autowired OrganizerProfileRepository organizers;
    @Autowired FeedbackRepository feedback;
    @Autowired UserInboxRepository inbox;
    @Autowired BrandingSettingRepository brandingSettings;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbc;
    @Autowired UpgradeRequestRepository upgrades;
    @Autowired RoleRevocationRequestRepository revocations;
    @Autowired VendorProfileRepository vendors;
    @Autowired com.prestigeplanner.user.notification.NotificationCommandWriter notificationWriter;
    @Autowired com.prestigeplanner.user.repository.UserOutboxRepository outbox;

    @Test
    void statusMigrationAndConsumerMaintainListProjection() {
        assertThat(jdbc.queryForObject("select count(*) from flyway_schema_history where version = '10' and success", Integer.class)).isEqualTo(1);
        UUID id = UUID.randomUUID();
        users.create(id, id + "@example.test", "ATTENDEE", false);
        assertThat(users.find(id).orElseThrow().getStatus()).isEqualTo("ACTIVE");
        var consumer = new UserRegisteredConsumer(inbox, users, organizers, attendees, vendors, upgrades, new ObjectMapper());
        UUID eventId = UUID.randomUUID();
        String locked = "{\"eventId\":\"" + eventId + "\",\"eventType\":\"UserStatusChanged\",\"payload\":{\"userId\":\"" + id + "\",\"status\":\"LOCKED\"}}";
        consumeInTransaction(consumer, locked);
        assertThat(users.findAllProfiles()).filteredOn(profile -> profile.getId().equals(id))
                .extracting(UserProfile::getStatus).containsExactly("LOCKED");
        String active = "{\"eventId\":\"" + UUID.randomUUID() + "\",\"eventType\":\"UserStatusChanged\",\"payload\":{\"userId\":\"" + id + "\",\"status\":\"ACTIVE\"}}";
        consumeInTransaction(consumer, active);
        consumeInTransaction(consumer, locked);
        assertThat(users.find(id).orElseThrow().getStatus()).isEqualTo("ACTIVE");
        assertThatThrownBy(() -> jdbc.update("update user_profiles set status = 'OTHER' where user_id = ?", id))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test
    void outboxMigrationClaimsAndRollback() {
        assertThat(jdbc.queryForObject("select count(*) from flyway_schema_history where version = '9' and success", Integer.class)).isEqualTo(1);
        UUID requestId = UUID.randomUUID();
        var payload = new com.prestigeplanner.user.notification.NotificationCommandPayload(requestId, UUID.randomUUID(),
                "test@example.test", "Test", "VENDOR", null, true, true);
        assertThatThrownBy(() -> notificationWriter.append("upgrade.submitted", requestId, payload))
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            notificationWriter.append("upgrade.submitted", requestId, payload);
            throw new IllegalStateException("rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("select count(*) from user_outbox where aggregate_id = ?", Integer.class, requestId)).isZero();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> notificationWriter.append("upgrade.submitted", requestId, payload));
        var claimed = outbox.claimBatch("test-publisher", 10, Instant.now().minusSeconds(300), 50);
        var event = claimed.stream().filter(e -> e.getAggregateId().equals(requestId)).findFirst().orElseThrow();
        assertThat(outbox.recordFailure(event.getEventId(), "test-publisher", "failure")).isEqualTo(1);
        var retry = outbox.claimBatch("test-publisher", 10, Instant.now().minusSeconds(300), 50);
        assertThat(retry).extracting(e -> e.getEventId()).contains(event.getEventId());
        assertThat(outbox.markPublished(event.getEventId(), "test-publisher")).isEqualTo(1);
    }


    @Test
    void brandingSettingsAreOwnedByUserSchema() {
        UUID updatedBy = UUID.randomUUID();
        brandingSettings.save(com.prestigeplanner.user.entity.BrandingSetting.builder()
                .key("branding.primaryColor")
                .value("#4f46e5")
                .updatedBy(updatedBy)
                .build());

        assertThat(brandingSettings.findById("branding.primaryColor"))
                .get()
                .extracting("value", "updatedBy")
                .containsExactly("#4f46e5", updatedBy);
    }

    @Test
    void profileRoundTripAndUpdatePreserveJoinedResponseFields() {
        UUID userId = UUID.randomUUID();
        String email = "attendee-" + userId + "@example.test";
        users.create(userId, email, "ATTENDEE", false);
        attendees.save(AttendeeProfile.builder()
                .id(UUID.randomUUID())
                .userId(userId)
                .displayName("Original Name")
                .phone("0900000000")
                .address("Ha Noi")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build());

        assertThat(users.find(userId)).get()
                .extracting("email", "fullName", "role", "verified", "phone", "address")
                .containsExactly(email, "Original Name", "ATTENDEE", false,
                        "0900000000", "Ha Noi");

        users.update(userId, UpdateProfileRequest.builder()
                .fullName("Updated Name").phone("0911111111").address("Ho Chi Minh").build());

        assertThat(users.find(userId)).get()
                .extracting("fullName", "phone", "website", "address")
                .containsExactly("Updated Name", "0911111111", null, "Ho Chi Minh");
    }

    /**
     * Every field the profile forms show must survive a save and come back on the next read; before V6
     * the update silently dropped all of these while the form still reported success.
     */
    @Test
    void attendeeProfileStoresDateOfBirthGenderInterestsAndDepartment() {
        UUID userId = UUID.randomUUID();
        users.create(userId, "attendee-" + userId + "@example.test", "ATTENDEE", true);
        attendees.save(AttendeeProfile.builder()
                .id(UUID.randomUUID())
                .userId(userId)
                .displayName("An")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build());

        users.update(userId, UpdateProfileRequest.builder()
                .dob(LocalDate.of(2001, 5, 17))
                .gender("FEMALE")
                .interests("Âm nhạc, Hội thảo")
                .department("Phòng Vận hành")
                .bio("Thích sự kiện công nghệ")
                .build());

        assertThat(users.find(userId)).get()
                .extracting("fullName", "dob", "gender", "interests", "department", "bio")
                .containsExactly("An", LocalDate.of(2001, 5, 17), "FEMALE", "Âm nhạc, Hội thảo",
                        "Phòng Vận hành", "Thích sự kiện công nghệ");
    }

    @Test
    void organizerProfileStoresTaxCodeRepresentativeAndCategoryAndKeepsThemWhenOmitted() {
        UUID userId = seedOrganizer("bio");

        users.update(userId, UpdateProfileRequest.builder()
                .taxCode("0316998877")
                .representative("Nguyễn Văn A")
                .category("Hội nghị doanh nghiệp")
                .build());
        // A later save that leaves them out must not erase them.
        users.update(userId, UpdateProfileRequest.builder().phone("0909000000").build());

        assertThat(users.find(userId)).get()
                .extracting("fullName", "phone", "taxCode", "representative", "category")
                .containsExactly("Prestige Events JSC", "0909000000", "0316998877", "Nguyễn Văn A",
                        "Hội nghị doanh nghiệp");
    }

    @Test
    void organizerProfileUpdateStoresAndReturnsSubmittedAddress() {
        UUID userId = seedOrganizer("Chuyen to chuc hoi nghi va su kien cao cap");

        users.update(userId, organizerUpdate());

        assertThat(jdbc.queryForObject(
                "select address from organizer_profiles where user_id = ?", String.class, userId))
                .isEqualTo("Quan 7, TP. Ho Chi Minh");
        assertThat(users.find(userId)).get()
                .extracting("fullName", "phone", "website", "address")
                .containsExactly("Prestige Events JSC", "0901234567",
                        "https://prestigeplanner.vn", "Quan 7, TP. Ho Chi Minh");
    }

    @Test
    void organizerProfileUpdateKeepsExistingBio() {
        UUID userId = seedOrganizer("Chuyen to chuc hoi nghi va su kien cao cap");

        users.update(userId, organizerUpdate());

        assertThat(jdbc.queryForObject(
                "select bio from organizer_profiles where user_id = ?", String.class, userId))
                .isEqualTo("Chuyen to chuc hoi nghi va su kien cao cap");
    }

    private static UpdateProfileRequest organizerUpdate() {
        return UpdateProfileRequest.builder()
                .fullName("Prestige Events JSC")
                .phone("0901234567")
                .website("https://prestigeplanner.vn")
                .address("Quan 7, TP. Ho Chi Minh")
                .build();
    }

    private UUID seedOrganizer(String bio) {
        UUID userId = UUID.randomUUID();
        users.create(userId, "organizer-" + userId + "@example.test", "ORGANIZER", true);
        organizers.save(OrganizerProfile.builder()
                .id(UUID.randomUUID())
                .userId(userId)
                .companyName("Prestige Events JSC")
                .bio(bio)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build());
        return userId;
    }

    @Test
    void userRegisteredConsumerCreatesAttendeeAndOrganizerWithValidDefaults() {
        var consumer = new UserRegisteredConsumer(
                inbox, users, organizers, attendees, vendors, upgrades, new ObjectMapper());
        UUID attendeeId = UUID.randomUUID();
        UUID organizerId = UUID.randomUUID();
        String attendeeEmail = "attendee-" + attendeeId + "@example.test";
        String organizerEmail = "organizer-" + organizerId + "@example.test";

        consumeInTransaction(consumer, userRegisteredEvent(
                UUID.randomUUID(), attendeeId, "ATTENDEE", "Attendee", "", attendeeEmail));
        consumeInTransaction(consumer, userRegisteredEvent(
                UUID.randomUUID(), organizerId, "ORGANIZER", "Organizer", "Organizer Co", organizerEmail));

        assertThat(users.findById(attendeeId)).isPresent();
        assertThat(attendees.findByUserId(attendeeId)).get()
                .extracting(AttendeeProfile::getCreatedAt, AttendeeProfile::getUpdatedAt)
                .doesNotContainNull();
        assertThat(users.findById(organizerId)).isPresent();
        OrganizerProfile organizer = organizers.findByUserId(organizerId).orElseThrow();
        assertThat(organizer.getCreatedAt()).isNotNull();
        assertThat(organizer.getUpdatedAt()).isNotNull();
        assertThat(organizer.getTotalRevenue()).isEqualByComparingTo("0");
        assertThat(organizer.getAvailableBalance()).isEqualByComparingTo("0");
    }

    /**
     * An admin promotes an attendee (auth-service publishes UserRoleChanged). A VENDOR keeps its
     * attendee profile; an ORGANIZER gets the organizer profile its events and payouts need, and from
     * then on the profile reads -- and its edits land in -- the organizer row.
     */
    @Test
    void userRoleChangedPromotesAnAttendeeOnceAndTheProfileFollowsTheNewRole() {
        var consumer = new UserRegisteredConsumer(
                inbox, users, organizers, attendees, vendors, upgrades, new ObjectMapper());
        UUID vendorId = UUID.randomUUID();
        UUID organizerId = UUID.randomUUID();
        consumeInTransaction(consumer, userRegisteredEvent(
                UUID.randomUUID(), vendorId, "ATTENDEE", "Vendor Person", "", "v-" + vendorId + "@example.test"));
        consumeInTransaction(consumer, userRegisteredEvent(
                UUID.randomUUID(), organizerId, "ATTENDEE", "Future Organizer", "", "o-" + organizerId + "@example.test"));

        UUID vendorEvent = UUID.randomUUID();
        consumeInTransaction(consumer, userRoleChangedEvent(vendorEvent, vendorId, "VENDOR", "Vendor Person"));
        consumeInTransaction(consumer, userRoleChangedEvent(vendorEvent, vendorId, "VENDOR", "Vendor Person"));
        consumeInTransaction(consumer, userRoleChangedEvent(UUID.randomUUID(), organizerId, "ORGANIZER", ""));

        assertThat(users.find(vendorId)).get()
                .extracting(UserProfile::getRole, UserProfile::getFullName)
                .containsExactly("VENDOR", "Vendor Person");
        assertThat(organizers.existsByUserId(vendorId)).isFalse();

        assertThat(users.find(organizerId).orElseThrow().getRole()).isEqualTo("ORGANIZER");
        assertThat(organizers.findByUserId(organizerId).orElseThrow().getCompanyName())
                .isEqualTo("Future Organizer");
        users.update(organizerId, UpdateProfileRequest.builder().fullName("Organizer Co").build());
        assertThat(users.find(organizerId).orElseThrow().getFullName()).isEqualTo("Organizer Co");
    }

    @Test
    void feedbackProjectionFilterSortingAndPaginationPreserveContract() {
        UUID olderId = saveFeedback("older", "PENDING", Instant.now().minusSeconds(30));
        UUID newerId = saveFeedback("newer", "PENDING", Instant.now());
        UUID resolvedId = saveFeedback("resolved", "RESOLVED", Instant.now().plusSeconds(1));

        var rows = feedback.findRows().stream()
                .filter(row -> row.getId().equals(olderId)
                        || row.getId().equals(newerId)
                        || row.getId().equals(resolvedId))
                .toList();
        assertThat(rows).extracting(row -> row.getName())
                .containsExactly("resolved", "newer", "older");
        var page = feedback.findByStatus(
                "PENDING", PageRequest.of(0, 1, Sort.by(Sort.Direction.DESC, "createdAt")));
        assertThat(page.getContent()).hasSize(1);
        assertThat(page.getContent().get(0).getSubject()).isEqualTo("newer");

        assertThat(feedback.resolve(resolvedId, "REPLY", "reviewed")).isEqualTo(1);
        assertThat(feedback.findById(resolvedId)).get()
                .extracting(Feedback::getStatus, Feedback::getAdminReply)
                .containsExactly("RESOLVED", "reviewed");
    }

    @Test
    void inboxDuplicateDeliveryIsIdempotentAndTracksCorrelation() {
        UUID eventId = UUID.randomUUID();
        assertThat(inbox.begin(eventId, "UserRegistered", "correlation-123")).isTrue();
        assertThat(inbox.begin(eventId, "UserRegistered", "correlation-123")).isFalse();

        assertThat(inbox.findById(eventId)).get()
                .extracting(UserInboxEvent::getEventType, UserInboxEvent::getCorrelationId,
                        UserInboxEvent::getDeliveryCount)
                .containsExactly("UserRegistered", "correlation-123", 2);
    }

    @Test
    void profileFeedbackAndInboxWritesRollBackTogether() {
        UUID userId = UUID.randomUUID();
        UUID feedbackId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        String rollbackEmail = "rollback-" + userId + "@example.test";

        assertThatThrownBy(() -> new TransactionTemplate(transactionManager)
                .executeWithoutResult(status -> {
                    users.create(userId, rollbackEmail, "ATTENDEE", false);
                    AttendeeProfile attendee = AttendeeProfile.builder()
                            .id(UUID.randomUUID())
                            .userId(userId)
                            .displayName("Rollback")
                            .createdAt(Instant.now())
                            .updatedAt(Instant.now())
                            .build();
                    attendees.save(attendee);
                    feedback.save(Feedback.builder()
                            .id(feedbackId)
                            .subject("rollback")
                            .message("rollback")
                            .category("TECH_ISSUE")
                            .status("PENDING")
                            .createdAt(Instant.now())
                            .updatedAt(Instant.now())
                            .build());
                    inbox.begin(eventId, "UserRegistered", "rollback-correlation");
                    throw new IllegalStateException("force rollback");
                }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("force rollback");

        assertThat(users.findById(userId)).isEmpty();
        assertThat(attendees.existsByUserId(userId)).isFalse();
        assertThat(feedback.findById(feedbackId)).isEmpty();
        assertThat(inbox.findById(eventId)).isEmpty();
    }

    @Test
    void kycMigrationAndPendingUniqueness() {
        assertThat(jdbc.queryForObject("select count(*) from flyway_schema_history where version = '8' and success", Integer.class)).isEqualTo(1);
        UUID userId = UUID.randomUUID();
        UUID upgradeId = UUID.randomUUID();
        insertUpgrade(upgradeId, userId);
        assertThatThrownBy(() -> insertUpgrade(UUID.randomUUID(), userId))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        UUID revocationId = UUID.randomUUID();
        insertRevocation(revocationId, userId);
        assertThatThrownBy(() -> insertRevocation(UUID.randomUUID(), userId))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        vendors.create(userId);
        vendors.create(userId);
        assertThat(vendors.findByUserId(userId)).isPresent();
    }

    @Test
    void reviewedRequestsRejectPendingUpdates() {
        UUID userId = UUID.randomUUID();
        UUID reviewer = UUID.randomUUID();
        UUID upgradeId = UUID.randomUUID();
        UUID revocationId = UUID.randomUUID();
        Instant now = Instant.now();
        insertUpgrade(upgradeId, userId);
        insertRevocation(revocationId, userId);
        assertThat(upgrades.beginApproval(upgradeId, reviewer, now)).isEqualTo(1);
        assertThat(revocations.beginApproval(revocationId, reviewer, now)).isEqualTo(1);
        assertThat(upgrades.beginApproval(upgradeId, reviewer, now)).isZero();
        assertThat(upgrades.existsByUserIdAndStatusIn(userId, java.util.List.of("APPROVING"))).isTrue();
        assertThat(revocations.existsByUserIdAndStatusIn(userId, java.util.List.of("APPROVING"))).isTrue();
        assertThatThrownBy(() -> insertUpgrade(UUID.randomUUID(), userId)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertRevocation(UUID.randomUUID(), userId)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(upgrades.rejectPending(upgradeId, reviewer, "note", now)).isZero();
        assertThat(upgrades.withdrawPending(upgradeId, userId, now)).isZero();
        assertThat(upgrades.updatePendingFields(upgradeId, userId, "VENDOR", "INDIVIDUAL", "Name", null,
                null, "0900000000", "Address", null, null, "Bank", "123456", "Name",
                "key", "proof.pdf", "application/pdf", 1L, now)).isZero();
        assertThat(revocations.beginApproval(revocationId, reviewer, now)).isZero();
        assertThat(revocations.rejectPending(revocationId, reviewer, "note", now)).isZero();
        assertThat(revocations.withdrawPending(revocationId, userId, now)).isZero();
        assertThat(revocations.updatePendingFields(revocationId, userId, "reason", now)).isZero();
        assertThat(upgrades.revertApprovingToPending(upgradeId)).isEqualTo(1);
        assertThat(upgrades.revertApprovingToPending(upgradeId)).isZero();
        assertThat(revocations.revertApprovingToPending(revocationId)).isEqualTo(1);
        assertThat(revocations.revertApprovingToPending(revocationId)).isZero();
        assertThat(upgrades.beginApproval(upgradeId, reviewer, now)).isEqualTo(1);
        assertThat(revocations.beginApproval(revocationId, reviewer, now)).isEqualTo(1);
        assertThat(upgrades.finishApproval(upgradeId)).isEqualTo(1);
        assertThat(revocations.finishApproval(revocationId)).isEqualTo(1);
        assertThat(upgrades.revertApprovingToPending(upgradeId)).isZero();
        assertThat(revocations.revertApprovingToPending(revocationId)).isZero();
    }

    @Test
    void approvedProfilesAreCopiedAndRevocationKeepsRows() {
        var consumer = new UserRegisteredConsumer(inbox, users, organizers, attendees, vendors, upgrades, new ObjectMapper());
        for (String role : java.util.List.of("ORGANIZER", "VENDOR")) {
            UUID userId = UUID.randomUUID();
            consumeInTransaction(consumer, userRegisteredEvent(UUID.randomUUID(), userId, "ATTENDEE", "Person", "", userId + "@example.test"));
            UUID requestId = UUID.randomUUID();
            insertUpgrade(requestId, userId);
            jdbc.update("update upgrade_requests set target_role = ?, tax_code = '1234567890', representative_name = 'Rep', status = 'APPROVING', reviewed_at = now() where id = ?", role, requestId);
            UUID eventId = UUID.randomUUID();
            String event = userRoleChangedEvent(eventId, userId, role, "Person");
            consumeInTransaction(consumer, event);
            consumeInTransaction(consumer, event);
            String table = role.equals("ORGANIZER") ? "organizer_profiles" : "vendor_profiles";
            String nameColumn = role.equals("ORGANIZER") ? "company_name" : "business_name";
            var row = jdbc.queryForMap("select " + nameColumn + ", tax_code, representative, phone, address, bank_name, bank_account, bank_owner, is_verified from " + table + " where user_id = ?", userId);
            assertThat(row.values()).contains("Name", "1234567890", "Rep", "0900000000", "Address", "Bank", "123456", true);
            assertThat(attendees.existsByUserId(userId)).isTrue();
            if (role.equals("VENDOR")) {
                assertThat(users.find(userId)).get().extracting("fullName", "phone", "address", "taxCode", "representative")
                        .containsExactly("Person", "0900000000", "Address", "1234567890", "Rep");
            }
            var partial = com.prestigeplanner.user.entity.UpgradeRequest.builder().legalName("Name").build();
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                if (role.equals("ORGANIZER")) organizers.copyApproved(userId, partial);
                else vendors.copyApproved(userId, partial);
            });
            assertThat(jdbc.queryForObject("select tax_code from " + table + " where user_id = ?", String.class, userId)).isEqualTo("1234567890");
            assertThat(jdbc.queryForObject("select representative from " + table + " where user_id = ?", String.class, userId)).isEqualTo("Rep");
            consumeInTransaction(consumer, userRoleChangedEvent(UUID.randomUUID(), userId, "ATTENDEE", "Person"));
            assertThat(users.find(userId).orElseThrow().getRole()).isEqualTo("ATTENDEE");
            assertThat(jdbc.queryForObject("select is_verified from " + table + " where user_id = ?", Boolean.class, userId)).isFalse();
        }
    }

    @Test
    void vendorBankAccountCreatesMissingRow() {
        UUID userId = UUID.randomUUID();
        users.create(userId, userId + "@example.test", "VENDOR", false);
        var service = new com.prestigeplanner.user.service.impl.UserServiceImpl(users, organizers, vendors);
        assertThat(service.findBankAccount(userId, "VENDOR").bankName()).isNull();
        var account = new com.prestigeplanner.user.service.UserService.BankAccount("Bank", "123456", "Owner");
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> service.updateBankAccount(userId, "VENDOR", account));
        assertThat(service.findBankAccount(userId, "VENDOR")).isEqualTo(account);
    }

    private void insertUpgrade(UUID id, UUID userId) {
        jdbc.update("""
                insert into upgrade_requests (id, user_id, target_role, entity_type, legal_name, phone, address,
                    bank_name, bank_account_number, bank_account_name, document_key, document_name,
                    document_content_type, document_size)
                values (?, ?, 'VENDOR', 'INDIVIDUAL', 'Name', '0900000000', 'Address',
                    'Bank', '123456', 'Name', 'key', 'proof.pdf', 'application/pdf', 1)
                """, id, userId);
    }

    private void insertRevocation(UUID id, UUID userId) {
        jdbc.update("insert into role_revocation_requests (id, user_id, \"current_role\", reason) values (?, ?, 'VENDOR', 'reason')", id, userId);
    }

    private UUID saveFeedback(String subject, String status, Instant createdAt) {
        UUID id = UUID.randomUUID();
        feedback.save(Feedback.builder()
                .id(id)
                .subject(subject)
                .message(subject + " message")
                .category("SUGGESTION")
                .status(status)
                .createdAt(createdAt)
                .updatedAt(createdAt)
                .build());
        return id;
    }

    private void consumeInTransaction(UserRegisteredConsumer consumer, String event) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            try {
                consumer.consume(event);
            } catch (Exception error) {
                throw new IllegalStateException(error);
            }
        });
    }

    private static String userRoleChangedEvent(UUID eventId, UUID userId, String role, String fullName) {
        return """
                {"eventId":"%s","eventType":"UserRoleChanged","correlationId":"role-%s","payload":{"userId":"%s","role":"%s","fullName":"%s"}}
                """.formatted(eventId, eventId, userId, role, fullName);
    }

    private static String userRegisteredEvent(
            UUID eventId, UUID userId, String role, String fullName, String companyName, String email) {
        return """
                {"eventId":"%s","eventType":"UserRegistered","correlationId":"user-registration-%s","payload":{"userId":"%s","email":"%s","role":"%s","fullName":"%s","companyName":"%s","isVerified":false}}
                """.formatted(eventId, eventId, userId, email, role, fullName, companyName);
    }
}
