package com.prestigeplanner.notification.service;

import com.prestigeplanner.notification.entity.NotificationSetting;
import com.prestigeplanner.notification.repository.NotificationSettingRepository;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NotificationSettingOwnershipTest {
    @Test
    void onlySendGridFlagCanBeWritten() {
        NotificationSettingRepository repository = mock(NotificationSettingRepository.class);
        NotificationSettingService service = new NotificationSettingService(repository);
        when(repository.findById(NotificationSettingService.SENDGRID_ACTIVE))
                .thenReturn(Optional.of(NotificationSetting.builder()
                        .key(NotificationSettingService.SENDGRID_ACTIVE).value("true").build()));

        service.update(Map.of(NotificationSettingService.SENDGRID_ACTIVE, "true"), UUID.randomUUID());

        verify(repository).save(org.mockito.ArgumentMatchers.any());
        assertThatThrownBy(() -> service.update(Map.of("api.stripeActive", "true"), UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not owned by Notification");
    }
}
