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
                inbox, users, organizers, attendees, new ObjectMapper());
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
                inbox, users, organizers, attendees, new ObjectMapper());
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
