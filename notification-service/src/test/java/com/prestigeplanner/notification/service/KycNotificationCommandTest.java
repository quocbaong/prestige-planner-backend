package com.prestigeplanner.notification.service;

import com.prestigeplanner.notification.dto.InternalEventRequest;
import com.prestigeplanner.notification.entity.NotificationEntity;
import com.prestigeplanner.notification.repository.InboxEventRepository;
import com.prestigeplanner.notification.repository.NotificationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class KycNotificationCommandTest {
    InboxEventRepository inbox = mock(InboxEventRepository.class);
    NotificationRepository rows = mock(NotificationRepository.class);
    EmailDeliveryService emails = mock(EmailDeliveryService.class);
    UserDirectoryClient users = mock(UserDirectoryClient.class);
    NotificationEventService service = new NotificationEventService(inbox, rows, emails, mock(OtpChallengeService.class), null, users, "http://localhost");
    UUID eventId = UUID.randomUUID(), userId = UUID.randomUUID(), adminId = UUID.randomUUID();
    String requestId = UUID.randomUUID().toString();
    InternalEventRequest command(String type, boolean applicant, boolean admin) {
        return InternalEventRequest.builder().eventId(eventId).eventType(type).payload(Map.of(
            "requestId", requestId, "userId", userId.toString(), "email", "user@example.test", "fullName", "Nguyễn An",
            "role", "VENDOR", "adminNote", "Cần bổ sung giấy tờ", "notifyApplicant", applicant, "notifyAdmins", admin)).build();
    }
    @ParameterizedTest
    @CsvSource({
        "upgrade.submitted,PENDING,Đã nhận hồ sơ nâng cấp",
        "upgrade.approved,APPROVED,Hồ sơ nâng cấp đã được phê duyệt",
        "upgrade.rejected,REJECTED,Hồ sơ nâng cấp bị từ chối",
        "role-revocation.submitted,PENDING,Đã nhận yêu cầu từ bỏ vai trò",
        "role-revocation.approved,APPROVED,Yêu cầu từ bỏ vai trò đã được phê duyệt",
        "role-revocation.rejected,REJECTED,Yêu cầu từ bỏ vai trò bị từ chối"})
    void applicantReceivesRowAndEmail(String type, String status, String title) {
        when(inbox.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1);
        service.accept(command(type, true, false));
        ArgumentCaptor<NotificationEntity> row = ArgumentCaptor.forClass(NotificationEntity.class);
        verify(rows).save(row.capture());
        assertThat(row.getValue().getUserId()).isEqualTo(userId);
        assertThat(row.getValue().getSourceEventId()).isEqualTo(eventId);
        assertThat(row.getValue().getTitle()).isEqualTo(title);
        assertThat(row.getValue().getType()).isEqualTo(type.startsWith("upgrade") ? "UPGRADE_REQUEST" : "ROLE_REVOCATION");
        assertThat(row.getValue().getData()).containsExactlyInAnyOrderEntriesOf(Map.of("requestId", requestId, "status", status));
        if (type.endsWith("rejected") || type.startsWith("role-revocation")) assertThat(row.getValue().getBody()).contains("Ghi chú: Cần bổ sung giấy tờ");
        if (type.equals("upgrade.approved")) assertThat(row.getValue().getBody()).contains("Vui lòng đăng nhập lại để sử dụng vai trò mới");
        verify(emails).queue(argThat(email -> email.getIdempotencyKey().equals(type + ":" + eventId)
            && email.getTo().equals("user@example.test") && email.getVariables().get("body").equals(row.getValue().getBody())
            && email.getTemplate().equals(type.startsWith("upgrade") ? "kyc-upgrade-result" : "role-revocation-result")));
        verifyNoInteractions(users);
    }
    @ParameterizedTest
    @CsvSource({"upgrade.submitted,Có hồ sơ nâng cấp mới", "upgrade.updated,Hồ sơ nâng cấp đã được cập nhật",
        "upgrade.withdrawn,Hồ sơ nâng cấp đã bị rút", "role-revocation.submitted,Có yêu cầu từ bỏ vai trò mới",
        "role-revocation.withdrawn,Yêu cầu từ bỏ vai trò đã được rút"})
    void adminsReceiveOnlyRows(String type, String title) {
        when(inbox.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1);
        UUID secondAdmin = UUID.randomUUID();
        when(users.recipients("ADMIN")).thenReturn(List.of(new UserDirectoryClient.Recipient(adminId, "a", "A", "ADMIN"), new UserDirectoryClient.Recipient(secondAdmin, "b", "B", "ADMIN")));
        service.accept(command(type, false, true));
        ArgumentCaptor<NotificationEntity> saved = ArgumentCaptor.forClass(NotificationEntity.class);
        verify(rows, times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(NotificationEntity::getUserId).containsExactlyInAnyOrder(adminId, secondAdmin);
        assertThat(saved.getAllValues()).allSatisfy(row -> { assertThat(row.getTitle()).isEqualTo(title); assertThat(row.getSourceEventId()).isEqualTo(eventId); assertThat(row.getData()).containsEntry("requestId", requestId); });
        verifyNoInteractions(emails);
    }
    @Test void duplicateDoesNotRepeatSideEffects() {
        when(inbox.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1, 0);
        when(users.recipients("ADMIN")).thenReturn(List.of(new UserDirectoryClient.Recipient(adminId, "a", "A", "ADMIN")));
        var request = command("upgrade.submitted", true, true);
        service.accept(request); service.accept(request);
        verify(rows, times(2)).save(any()); verify(emails).queue(any()); verify(users).recipients("ADMIN");
    }
    @Test void directoryFailurePropagates() {
        when(inbox.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1);
        when(users.recipients("ADMIN")).thenThrow(new UserDirectoryUnavailableException("ADMIN", new RuntimeException()));
        assertThatThrownBy(() -> service.accept(command("upgrade.submitted", false, true))).isInstanceOf(UserDirectoryUnavailableException.class);
    }
}
