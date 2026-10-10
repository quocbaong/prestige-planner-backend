package com.prestigeplanner.event.integration;

import com.prestigeplanner.event.EventServiceApplication;
import com.prestigeplanner.event.client.TicketCatalogPort;
import com.prestigeplanner.event.dto.request.ReviewRequest;
import com.prestigeplanner.event.dto.response.ReviewResponse;
import com.prestigeplanner.event.entity.Review;
import com.prestigeplanner.event.repository.ReviewRepository;
import com.prestigeplanner.event.service.ReviewService;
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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Characterization tests for the review slice - the safety net for moving the review logic out
 * of {@code EventApplicationService} into {@code ReviewServiceImpl}.
 *
 * <p>Assertions go through {@link ReviewService} only, the contract the extraction must keep.
 *
 * <p>Unlike the venue and template slices, {@code reviews.event_id} carries a foreign key to
 * {@code events}, so every test needs a real event row. The fixture is a plain JDBC insert of
 * the eleven columns that have no default, deliberately not routed through the service's own
 * event-creation path: the review net must not go red because the event slice changed.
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
class ReviewServiceCharacterizationTest {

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

    @Autowired ReviewService reviews;

    /** Read the table directly, so "stored" is proved separately from "mapped back". */
    @Autowired ReviewRepository reviewRepository;

    /** Fixture plumbing only - inserts the event a review has to point at. */
    @Autowired JdbcTemplate jdbc;

    @Test
    void saveStoresTheReviewAndReturnsTheEventItBelongsTo() {
        UUID organizer = UUID.randomUUID();
        UUID reviewer = UUID.randomUUID();
        UUID eventId = givenEvent(organizer, "Gala Night", "https://cdn.example/banner.png");

        ReviewResponse saved = reviews.save(reviewer, review(eventId, "4.0", "Lovely evening"));

        assertThat(saved.getId()).isNotNull();
        assertThat(saved.getEventId()).isEqualTo(eventId);
        assertThat(saved.getUserId()).isEqualTo(reviewer);
        assertThat(saved.getRating()).isEqualByComparingTo("4.0");
        assertThat(saved.getComment()).isEqualTo("Lovely evening");
        assertThat(saved.getCreatedAt()).isNotNull();
        // The mapper joins the event, so the caller gets the title and banner without a second call.
        assertThat(saved.getEventTitle()).isEqualTo("Gala Night");
        assertThat(saved.getEventBannerUrl()).isEqualTo("https://cdn.example/banner.png");

        Review stored = reviewRepository.findByEventIdAndUserId(eventId, reviewer).orElseThrow();
        assertThat(stored.getRating()).isEqualByComparingTo("4.0");
        assertThat(stored.getComment()).isEqualTo("Lovely evening");
        // The native insert hardcodes is_public = true; nothing in the request can turn it off.
        assertThat(stored.isPublicReview()).isTrue();
    }

    @Test
    void saveRejectsAMissingEventIdAndARatingOutsideOneToFive() {
        UUID reviewer = UUID.randomUUID();
        UUID eventId = givenEvent(UUID.randomUUID(), "Gala Night", null);

        assertBadRequest(() -> reviews.save(reviewer, review(null, "4.0", "no event")),
                "eventId is required");
        assertBadRequest(() -> reviews.save(reviewer, review(eventId, null, "no rating")),
                "Rating must be between 1.0 and 5.0");
        assertBadRequest(() -> reviews.save(reviewer, review(eventId, "0.9", "too low")),
                "Rating must be between 1.0 and 5.0");
        assertBadRequest(() -> reviews.save(reviewer, review(eventId, "5.1", "too high")),
                "Rating must be between 1.0 and 5.0");

        // Both bounds are inclusive.
        assertThat(reviews.save(reviewer, review(eventId, "1.0", "lowest")).getRating())
                .isEqualByComparingTo("1.0");
        assertThat(reviews.save(reviewer, review(eventId, "5.0", "highest")).getRating())
                .isEqualByComparingTo("5.0");

        // A well-formed id that matches no row is a 404, not a 400.
        assertNotFound(() -> reviews.save(reviewer, review(UUID.randomUUID(), "4.0", "ghost event")));
    }

    @Test
    void saveIsAnUpsertKeyedOnEventAndUser() {
        UUID reviewer = UUID.randomUUID();
        UUID eventId = givenEvent(UUID.randomUUID(), "Gala Night", null);

        ReviewResponse first = reviews.save(reviewer, review(eventId, "2.0", "First thought"));
        ReviewResponse second = reviews.save(reviewer, review(eventId, "5.0", "Changed my mind"));

        // Same row, same id: the unique constraint on (event_id, user_id) drives an update,
        // not a second insert, so a user cannot leave two reviews on one event.
        assertThat(second.getId()).isEqualTo(first.getId());
        assertThat(second.getRating()).isEqualByComparingTo("5.0");
        assertThat(second.getComment()).isEqualTo("Changed my mind");
        assertThat(reviewRepository.findByEventIdAndUserId(eventId, reviewer).orElseThrow().getComment())
                .isEqualTo("Changed my mind");
        assertThat(reviewRepository.findByUserIdOrderByCreatedAtDesc(reviewer)).hasSize(1);
    }

    @Test
    void saveRoundsTheRatingToTheColumnsSingleDecimal() {
        // Pinned as-is: rating is NUMERIC(2,1) while the request accepts any BigDecimal in
        // [1,5], so two decimal places are silently rounded away by the database. 4.55 does not
        // come back as 4.55.
        UUID reviewer = UUID.randomUUID();
        UUID eventId = givenEvent(UUID.randomUUID(), "Gala Night", null);

        ReviewResponse saved = reviews.save(reviewer, review(eventId, "4.55", "Very good"));

        assertThat(saved.getRating()).isEqualByComparingTo("4.6");
        assertThat(reviewRepository.findByEventIdAndUserId(eventId, reviewer).orElseThrow().getRating())
                .isEqualByComparingTo("4.6");
    }

    @Test
    void eventReviewsHideNonPublicReviewsThatFindByUserStillShows() {
        UUID organizer = UUID.randomUUID();
        UUID reviewer = UUID.randomUUID();
        // A second author, because uq_review_event_user allows one review per user per event -
        // public or not, the same author cannot hold both a visible and a hidden review here.
        UUID moderatedAuthor = UUID.randomUUID();
        UUID eventId = givenEvent(organizer, "Gala Night", null);
        ReviewResponse published = reviews.save(reviewer, review(eventId, "4.0", "Published"));

        // The service has no way to file a non-public review - the insert hardcodes is_public.
        // One is planted directly so the read paths' moderation rule is pinned.
        UUID hiddenId = UUID.randomUUID();
        Instant now = Instant.now();
        reviewRepository.save(Review.builder()
                .id(hiddenId)
                .eventId(eventId)
                .userId(moderatedAuthor)
                .rating(new BigDecimal("2.0"))
                .comment("Awaiting moderation")
                .publicReview(false)
                .createdAt(now)
                .updatedAt(now)
                .build());

        // Public listing: only the public review.
        assertThat(reviews.findByEvent(eventId))
                .extracting(ReviewResponse::getId)
                .containsExactly(published.getId());
        // Each author still sees their own review, moderated or not.
        assertThat(reviews.findByUser(reviewer))
                .extracting(ReviewResponse::getId)
                .containsExactly(published.getId());
        assertThat(reviews.findByUser(moderatedAuthor))
                .extracting(ReviewResponse::getId)
                .containsExactly(hiddenId);
    }

    @Test
    void findByEventRefusesAnUnknownEvent() {
        assertNotFound(() -> reviews.findByEvent(UUID.randomUUID()));
    }

    @Test
    void reviewResponsesNeverCarryAUserName() {
        // Pinned as-is: ReviewResponse declares userName, but nothing ever sets it - the mapper
        // fills id, eventId, userId, title, banner, rating, comment and createdAt only. The field
        // is part of the response contract and is always null.
        UUID reviewer = UUID.randomUUID();
        UUID eventId = givenEvent(UUID.randomUUID(), "Gala Night", null);

        assertThat(reviews.save(reviewer, review(eventId, "4.0", "Lovely")).getUserName()).isNull();
        assertThat(reviews.findByUser(reviewer)).allSatisfy(r -> assertThat(r.getUserName()).isNull());
        assertThat(reviews.findByEvent(eventId)).allSatisfy(r -> assertThat(r.getUserName()).isNull());
    }

    // ------------------------------------------------------------------ fixtures

    /** Inserts the eleven event columns that carry no default. Returns the new event id. */
    private UUID givenEvent(UUID organizer, String title, String bannerUrl) {
        UUID id = UUID.randomUUID();
        Instant start = Instant.now().plus(1, ChronoUnit.DAYS);
        jdbc.update(
                """
                insert into events(id,organizer_id,title,slug,description,venue,address,city,
                                   banner_url,start_date,end_date)
                values(?,?,?,?,?,?,?,?,?,?,?)
                """,
                id,
                organizer,
                title,
                "slug-" + id,
                "Description",
                "Grand Hall",
                "12 Sukhumvit Rd",
                "Bangkok",
                bannerUrl,
                Timestamp.from(start),
                Timestamp.from(start.plus(1, ChronoUnit.HOURS)));
        return id;
    }

    private static ReviewRequest review(UUID eventId, String rating, String comment) {
        return new ReviewRequest(eventId, rating == null ? null : new BigDecimal(rating), comment);
    }

    private static void assertBadRequest(ThrowingCallable call, String message) {
        assertThatThrownBy(call)
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining(message)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST));
    }

    private static void assertNotFound(ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Event not found with id:")
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.NOT_FOUND));
    }
}
