package com.prestigeplanner.event.repository;

import com.prestigeplanner.event.entity.Review;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.Optional;

@Repository
public interface ReviewRepository extends JpaRepository<Review, UUID> {
    Optional<Review> findByEventIdAndUserId(UUID eventId, UUID userId);
    List<Review> findByUserIdOrderByCreatedAtDesc(UUID userId);
    List<Review> findByEventIdAndPublicReviewTrueOrderByCreatedAtDesc(UUID eventId);

    @Query(value = """
            select e.organizer_id, round(avg(r.rating), 1) as avg_rating, count(r.id) as review_count
            from reviews r
            join events e on e.id = r.event_id
            where r.is_public = true and e.organizer_id is not null
            group by e.organizer_id
            """, nativeQuery = true)
    List<Object[]> summarizeOrganizerRatings();

    @Query(value = """
            select r.event_id, round(avg(r.rating), 1) as avg_rating, count(r.id) as review_count
            from reviews r
            where r.is_public = true and r.event_id is not null
            group by r.event_id
            """, nativeQuery = true)
    List<Object[]> summarizeEventRatings();

    @Modifying
    @Transactional
    @Query(value = """
            insert into reviews(id,event_id,user_id,rating,comment,is_public,created_at,updated_at)
            values(:id,:eventId,:userId,:rating,:comment,true,now(),now())
            on conflict(event_id,user_id) do update set
                rating = excluded.rating,
                comment = excluded.comment,
                updated_at = now()
            """, nativeQuery = true)
    int upsertReview(
            @Param("id") UUID id,
            @Param("eventId") UUID eventId,
            @Param("userId") UUID userId,
            @Param("rating") BigDecimal rating,
            @Param("comment") String comment);
}
