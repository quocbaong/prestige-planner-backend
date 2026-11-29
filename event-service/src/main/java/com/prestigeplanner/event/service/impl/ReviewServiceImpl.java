package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.dto.request.ReviewRequest;
import com.prestigeplanner.event.dto.response.ReviewResponse;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.entity.Review;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.repository.ReviewRepository;
import com.prestigeplanner.event.service.ReviewService;

import static com.prestigeplanner.event.support.EventExceptions.bad;
import static com.prestigeplanner.event.support.EventExceptions.notFound;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Owns the review slice outright, against {@link ReviewRepository}, which returns {@link Review}.
 * The old path went through {@code EventRepositoryCustomImpl}: reads arrived as
 * {@code Map<String, Object>} flattened by {@code reviewMap}, and the event's title and banner came
 * from two separate lookups - {@code eventTitle()} for the title, then {@code findById()} again
 * inside the mapper for the banner.
 *
 * <p>Here the event row is read once and supplies both. That is the same row the two old lookups
 * read, so nothing about the response changes; it is one query instead of two only because a single
 * {@link Event} carries the title and the banner together, which the flattened map could not.
 *
 * <p>Validation is unchanged: a null event id and a rating outside [1, 5] are the only rejections,
 * both answered 400. Everything else the database decides - {@code rating} is {@code NUMERIC(2,1)}
 * so 4.55 is stored as 4.6, and the unique constraint on {@code (event_id, user_id)} is what makes
 * a second save an update rather than a second row. Both were pinned by the characterization tests
 * before this move.
 *
 * <p>{@code ReviewResponse.userName} stays null: the old mapper never set it either, and a test
 * pins that it is never populated.
 */
@Service
@RequiredArgsConstructor
public class ReviewServiceImpl implements ReviewService {

    private final ReviewRepository reviews;
    private final EventRepository events;

    @Override
    public List<ReviewResponse> findByUser(UUID user) {
        // No existence check on the event here, as before: each review reports the title and banner
        // it finds, and a review whose event is gone maps to nulls rather than failing the listing.
        return reviews.findByUserIdOrderByCreatedAtDesc(user).stream()
                .map(review -> response(review, event(review.getEventId())))
                .toList();
    }

    @Override
    public ReviewResponse save(UUID user, ReviewRequest r) {
        if (r.getEventId() == null) throw bad("eventId is required");
        if (r.getRating() == null
                || r.getRating().compareTo(BigDecimal.ONE) < 0
                || r.getRating().compareTo(BigDecimal.valueOf(5)) > 0)
            throw bad("Rating must be between 1.0 and 5.0");

        // A well-formed id matching no row is a 404, not a 400 - the rating above was already
        // accepted as valid, so this is not the caller getting the payload wrong.
        Event event = events.findById(r.getEventId()).orElseThrow(() -> notFound(r.getEventId()));

        // Resolve the row's current id before the upsert, so the response keeps reporting the same
        // id after an update as it did after the insert.
        UUID id = reviews.findByEventIdAndUserId(r.getEventId(), user)
                .map(Review::getId)
                .orElseGet(UUID::randomUUID);
        reviews.upsertReview(id, r.getEventId(), user, r.getRating(), r.getComment());

        // Read the written row back rather than mapping the request. The request is not the truth
        // about what was saved: the database rounds the rating to the column's single decimal, so
        // reporting r.getRating() would hand the caller a 4.55 the table never held.
        return response(reviews.findByEventIdAndUserId(r.getEventId(), user).orElseThrow(), event);
    }

    @Override
    public List<ReviewResponse> findByEvent(UUID eventId) {
        Event event = events.findById(eventId).orElseThrow(() -> notFound(eventId));
        // Public only - the moderated-out reviews stay visible to their own author through
        // findByUser, but not here.
        return reviews.findByEventIdAndPublicReviewTrueOrderByCreatedAtDesc(eventId).stream()
                .map(review -> response(review, event))
                .toList();
    }

    @Override
    public List<Map<String, Object>> summarizeOrganizerRatings() {
        return mapRatingRows("organizerId", reviews.summarizeOrganizerRatings());
    }

    @Override
    public List<Map<String, Object>> summarizeEventRatings() {
        return mapRatingRows("eventId", reviews.summarizeEventRatings());
    }

    private static List<Map<String, Object>> mapRatingRows(String idKey, List<Object[]> rows) {
        return rows.stream()
                .map(row -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put(idKey, row[0] == null ? null : row[0].toString());
                    item.put("averageRating", row[1] instanceof Number n ? n.doubleValue() : null);
                    item.put("reviewCount", row[2] instanceof Number n ? n.longValue() : 0L);
                    return item;
                })
                .toList();
    }

    /** Null when the event row is gone, which the mapping renders as a null title and banner. */
    private Event event(UUID eventId) {
        return events.findById(eventId).orElse(null);
    }

    private static ReviewResponse response(Review r, Event event) {
        ReviewResponse x = new ReviewResponse();
        x.setId(r.getId());
        x.setEventId(r.getEventId());
        x.setUserId(r.getUserId());
        x.setEventTitle(event == null ? null : event.getTitle());
        x.setEventBannerUrl(event == null ? null : event.getBannerUrl());
        x.setRating(r.getRating());
        x.setComment(r.getComment());
        x.setCreatedAt(r.getCreatedAt());
        return x;
    }
}
