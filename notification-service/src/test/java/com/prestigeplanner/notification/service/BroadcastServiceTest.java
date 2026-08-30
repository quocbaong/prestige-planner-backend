package com.prestigeplanner.notification.service;

import com.prestigeplanner.notification.dto.BroadcastRequest;
import com.prestigeplanner.notification.entity.BroadcastEntity;
import com.prestigeplanner.notification.repository.BroadcastRepository;
import com.prestigeplanner.notification.repository.NotificationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BroadcastServiceTest {
    @Mock BroadcastRepository broadcasts;
    @Mock NotificationRepository notifications;
    @Mock UserDirectoryClient users;
    @InjectMocks BroadcastService service;

    @Test
    void pageMergesNewBroadcastsWithUnlinkedLegacyHistoryAndCalculatesOpenRate() {
        UUID broadcastId = UUID.randomUUID();
        BroadcastEntity broadcast = BroadcastEntity.builder().id(broadcastId).targetGroup("ATTENDEE")
                .title("New title").message("New body").sentAt(Instant.parse("2026-08-26T00:00:00Z"))
                .createdAt(Instant.parse("2026-08-26T00:00:00Z")).build();
        NotificationRepository.LegacyBroadcastHistoryProjection legacy = mock(NotificationRepository.LegacyBroadcastHistoryProjection.class);
        when(legacy.getType()).thenReturn("BROADCAST");
        when(legacy.getTitle()).thenReturn("Legacy title");
        when(legacy.getSentAt()).thenReturn(Instant.parse("2026-08-25T00:00:00Z"));
        when(legacy.getReach()).thenReturn(3L);
        when(legacy.getReadCount()).thenReturn(1L);
        when(legacy.getBody()).thenReturn("Legacy body");
        when(broadcasts.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(broadcast));
        when(notifications.findLegacyBroadcastHistory()).thenReturn(List.of(legacy));
        when(notifications.countBySourceEventId(broadcastId)).thenReturn(2L);
        when(notifications.countBySourceEventIdAndIsReadTrue(broadcastId)).thenReturn(1L);

        var response = service.page();

        assertThat(response.getHistory()).hasSize(2);
        assertThat(response.getHistory().get(0).getViewRate()).isEqualTo("50.0%");
        assertThat(response.getHistory().get(1).getViewRate()).isEqualTo("33.3%");
        assertThat(response.getStats().getTotalReach()).isEqualTo("5");
        assertThat(response.getStats().getAvgOpenRate()).isEqualTo("40.0%");
    }

    @Test
    void sentCountUsesPersistedRecipientsAfterFilteringNullAndDuplicateIds() {
        UUID first = UUID.randomUUID();
        when(users.recipients("ATTENDEE")).thenReturn(List.of(
                new UserDirectoryClient.Recipient(null, null, null, null),
                new UserDirectoryClient.Recipient(first, null, null, "ATTENDEE"),
                new UserDirectoryClient.Recipient(first, null, null, "ATTENDEE"),
                new UserDirectoryClient.Recipient(UUID.randomUUID(), null, null, "ATTENDEE")));
        when(notifications.countBySourceEventId(any(UUID.class))).thenReturn(2L);

        service.send(BroadcastRequest.builder().title("Title").body("Body").target("attendee").type("News").build(), UUID.randomUUID());

        verify(notifications, times(2)).save(any());
        verify(notifications).flush();
        ArgumentCaptor<BroadcastEntity> captor = ArgumentCaptor.forClass(BroadcastEntity.class);
        verify(broadcasts).save(captor.capture());
        assertThat(captor.getValue().getSentCount()).isEqualTo(2);
        assertThat(captor.getValue().getStatus()).isEqualTo("SENT");
    }

    @Test
    void userDirectoryFailureReturnsServiceUnavailableAndDoesNotWriteBroadcast() {
        when(users.recipients("all")).thenThrow(new UserDirectoryUnavailableException("all", new IllegalStateException("down")));

        assertThatThrownBy(() -> service.send(BroadcastRequest.builder().title("Title").body("Body").build(), UUID.randomUUID()))
                .isInstanceOf(UserDirectoryUnavailableException.class);
        verifyNoInteractions(notifications, broadcasts);
    }
}
