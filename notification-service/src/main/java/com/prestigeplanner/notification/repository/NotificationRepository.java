package com.prestigeplanner.notification.repository;

import com.prestigeplanner.notification.entity.NotificationEntity;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.*;

public interface NotificationRepository extends JpaRepository<NotificationEntity, UUID> {
    List<NotificationEntity> findByUserIdOrderByCreatedAtDesc(UUID userId);
    @Modifying
    @Query("update NotificationEntity n set n.isRead = true, n.readAt = :readAt where n.userId = :userId and n.isRead = false")
    int markAllRead(@Param("userId") UUID userId, @Param("readAt") Instant readAt);
    Optional<NotificationEntity> findByIdAndUserId(UUID id, UUID userId);
    long countBySourceEventId(UUID sourceEventId);
    long countBySourceEventIdAndIsReadTrue(UUID sourceEventId);

    @Query(value = """
            SELECT n.type AS type,
                   n.title AS title,
                   MIN(n.created_at) AS sent_at,
                   COUNT(n.id) AS reach,
                   COUNT(n.read_at) AS read_count,
                   MAX(n.body) AS body
            FROM notifications n
            WHERE n.type IN ('SYSTEM', 'BROADCAST')
              AND n.source_event_id IS NULL
            GROUP BY n.type, n.title
            ORDER BY MIN(n.created_at) DESC
            """, nativeQuery = true)
    List<LegacyBroadcastHistoryProjection> findLegacyBroadcastHistory();

    interface LegacyBroadcastHistoryProjection {
        String getType();
        String getTitle();
        Instant getSentAt();
        long getReach();
        long getReadCount();
        String getBody();
    }
}
