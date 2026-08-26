package com.prestigeplanner.user.repository;

import com.prestigeplanner.user.dto.response.FeedbackRowResponse;
import com.prestigeplanner.user.entity.Feedback;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
public interface FeedbackRepository extends JpaRepository<Feedback, UUID> {
    @Query(value = """
            select f.id as id,
                   f.category as category,
                   f.message as message,
                   f.status as status,
                   f.admin_reply as reply,
                   f.created_at as created,
                   f.subject as name,
                   coalesce(u.email, '') as email
              from feedbacks f
              left join user_profiles u on u.user_id = f.user_id
             order by f.created_at desc
            """, nativeQuery = true)
    List<FeedbackRowProjection> findRowViews();

    default List<FeedbackRowResponse> findRows() {
        return findRowViews().stream()
                .map(v -> new FeedbackRowResponse(
                        v.getId(),
                        v.getCategory(),
                        v.getMessage(),
                        v.getStatus(),
                        v.getReply(),
                        v.getCreated(),
                        v.getName(),
                        v.getEmail()))
                .toList();
    }

    Page<Feedback> findByStatus(String status, Pageable pageable);

    default void createSeed(String name, String message, String category) {
        Instant now = Instant.now();
        save(Feedback.builder()
                .id(UUID.randomUUID())
                .subject(name)
                .message(message)
                .category(category)
                .status("PENDING")
                .createdAt(now)
                .updatedAt(now)
                .build());
    }

    @Modifying
    @Transactional
    @Query("""
            update Feedback f
               set f.status = 'RESOLVED',
                   f.adminReply = case when :action in ('REPLY', 'WARN') then :reply else f.adminReply end,
                   f.resolvedAt = CURRENT_TIMESTAMP,
                   f.updatedAt = CURRENT_TIMESTAMP
             where f.id = :id
            """)
    int resolve(
            @Param("id") UUID id,
            @Param("action") String action,
            @Param("reply") String reply);

    interface FeedbackRowProjection {
        UUID getId();
        String getCategory();
        String getMessage();
        String getStatus();
        String getReply();
        Instant getCreated();
        String getName();
        String getEmail();
    }
}
