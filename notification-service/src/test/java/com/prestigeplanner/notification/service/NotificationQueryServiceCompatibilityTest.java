package com.prestigeplanner.notification.service;

import com.prestigeplanner.notification.entity.NotificationEntity;
import com.prestigeplanner.notification.repository.NotificationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationQueryServiceCompatibilityTest {
    @Mock NotificationRepository notifications;
    @InjectMocks NotificationQueryService service;

    @Test
    void preservesLegacyNotificationShapeAndReadProjection() {
        UUID userId = UUID.randomUUID();
        UUID notificationId = UUID.randomUUID();
        when(notifications.findByUserIdOrderByCreatedAtDesc(userId)).thenReturn(List.of(
                NotificationEntity.builder().id(notificationId).userId(userId).type("TICKET_CONFIRMED")
                        .title("Ticket").body("Confirmed").isRead(false).createdAt(Instant.now()).build()));

        var result = service.list(userId);

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getId()).isEqualTo(notificationId);
        assertThat(result.get(0).getType()).isEqualTo("approval");
        assertThat(result.get(0).getActionLabel()).isEqualTo("CHI TIẾT VÉ");
        assertThat(result.get(0).isUnread()).isTrue();
        assertThat(result.get(0).isNew()).isTrue();
    }
}
