package com.prestigeplanner.notification.service;

import com.prestigeplanner.notification.dto.EmailRequest;
import com.prestigeplanner.notification.dto.InternalEventRequest;
import com.prestigeplanner.notification.repository.InboxEventRepository;
import com.prestigeplanner.notification.repository.NotificationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import com.prestigeplanner.notification.entity.NotificationEntity;
import org.mockito.ArgumentCaptor;

import java.util.UUID;
import java.util.Map;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class NotificationEventServiceIdempotencyTest {
    @Mock InboxEventRepository inboxEvents;
    @Mock NotificationRepository notifications;
    @Mock EmailDeliveryService emails;
    @Mock OtpChallengeService otpChallenges;
    NotificationEventService service;

    @BeforeEach
    void setUp() {
        service = new NotificationEventService(inboxEvents, notifications, emails, otpChallenges, null, null, "https://example.test/");
    }

    @Test
    void duplicateRegistrationConfirmedCreatesOneNotificationPerRecipientAndOneEmail() {
        UUID eventId = UUID.randomUUID();
        UUID attendeeId = UUID.randomUUID();
        UUID organizerId = UUID.randomUUID();
        UUID registrationId = UUID.randomUUID();
        when(inboxEvents.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1, 0);
        var request = InternalEventRequest.builder().eventId(eventId).eventType("registration.confirmed")
                .payload(Map.of(
                        "registrationId", registrationId.toString(),
                        "attendee", Map.of("id", attendeeId.toString(), "email", "attendee@example.test", "displayName", "Attendee"),
                        "organizer", Map.of("id", organizerId.toString(), "email", "organizer@example.test"),
                        "event", Map.of("id", UUID.randomUUID().toString(), "title", "Launch event", "startDate", "2026-08-26T12:00:00Z"),
                        "tickets", List.of(Map.of("ticketCode", "VIP-1", "ticketType", Map.of("name", "VIP", "price", 100)))))
                .build();

        service.accept(request);
        service.accept(request);

        verify(inboxEvents).incrementDelivery(eventId);
        ArgumentCaptor<NotificationEntity> saved = ArgumentCaptor.forClass(NotificationEntity.class);
        verify(notifications, times(2)).save(saved.capture());
        org.assertj.core.api.Assertions.assertThat(saved.getAllValues()).extracting(NotificationEntity::getUserId)
                .containsExactlyInAnyOrder(attendeeId, organizerId);
        verify(emails).queue(argThat(email -> email.getIdempotencyKey().equals("registration-confirmed:" + registrationId)
                && email.getTo().equals("attendee@example.test")));
        verifyNoMoreInteractions(emails);
    }

    @Test
    void registrationConfirmedGeneratesDynamicQrUrlsForOfflineEvent() {
        UUID eventId = UUID.randomUUID();
        UUID attendeeId = UUID.randomUUID();
        UUID registrationId = UUID.randomUUID();
        when(inboxEvents.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1);
        var request = InternalEventRequest.builder().eventId(eventId).eventType("registration.confirmed")
                .payload(Map.of(
                        "registrationId", registrationId.toString(),
                        "attendee", Map.of("id", attendeeId.toString(), "email", "attendee@example.test", "displayName", "Nguyễn Văn A"),
                        "event", Map.of("id", UUID.randomUUID().toString(), "title", "Offline Music Fest", "startDate", "2026-08-26T12:00:00Z", "venue", "Sân vận động Thống Nhất", "address", "123 Thống Nhất"),
                        "tickets", List.of(Map.of("ticketCode", "OFFLINE-99", "ticketType", Map.of("name", "Standard", "price", 50000)))))
                .build();

        service.accept(request);

        ArgumentCaptor<EmailRequest> emailCaptor = ArgumentCaptor.forClass(EmailRequest.class);
        verify(emails).queue(emailCaptor.capture());
        EmailRequest email = emailCaptor.getValue();
        org.assertj.core.api.Assertions.assertThat(email.getTemplate()).isEqualTo("ticket-confirmation");
        org.assertj.core.api.Assertions.assertThat(email.getVariables().get("isOffline")).isEqualTo(true);
        org.assertj.core.api.Assertions.assertThat(email.getVariables().get("isOnline")).isEqualTo(false);
        String qrUrl = (String) email.getVariables().get("primaryDynamicQrUrl");
        org.assertj.core.api.Assertions.assertThat(qrUrl).isEqualTo("https://example.test/attendee/tickets");

        ArgumentCaptor<NotificationEntity> notifCaptor = ArgumentCaptor.forClass(NotificationEntity.class);
        verify(notifications).save(notifCaptor.capture());
        NotificationEntity notif = notifCaptor.getValue();
        org.assertj.core.api.Assertions.assertThat(notif.getTitle()).isEqualTo("Đăng ký vé thành công");
        org.assertj.core.api.Assertions.assertThat(notif.getBody()).contains("mã QR");
        org.assertj.core.api.Assertions.assertThat(notif.getData().get("isOnline")).isEqualTo(false);
        org.assertj.core.api.Assertions.assertThat(notif.getData().get("actionLabel")).isEqualTo("CHI TIẾT VÉ");
    }

    @Test
    void registrationConfirmedGeneratesWaitingRoomUrlForOnlineEvent() {
        UUID eventId = UUID.randomUUID();
        UUID attendeeId = UUID.randomUUID();
        UUID registrationId = UUID.randomUUID();
        UUID targetEventId = UUID.randomUUID();
        when(inboxEvents.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1);
        var request = InternalEventRequest.builder().eventId(eventId).eventType("registration.confirmed")
                .payload(Map.of(
                        "registrationId", registrationId.toString(),
                        "attendee", Map.of("id", attendeeId.toString(), "email", "attendee@example.test", "displayName", "Nguyễn Văn A"),
                        "event", Map.of("id", targetEventId.toString(), "title", "Online Webinar 2026", "format", "ONLINE", "startDate", "2026-08-26T12:00:00Z", "venue", "Trực tuyến qua Zoom", "address", "Trực tuyến"),
                        "tickets", List.of(Map.of("ticketCode", "ONLINE-99", "ticketType", Map.of("name", "Standard", "price", 50000)))))
                .build();

        service.accept(request);

        ArgumentCaptor<EmailRequest> emailCaptor = ArgumentCaptor.forClass(EmailRequest.class);
        verify(emails).queue(emailCaptor.capture());
        EmailRequest email = emailCaptor.getValue();
        org.assertj.core.api.Assertions.assertThat(email.getTemplate()).isEqualTo("ticket-confirmation");
        org.assertj.core.api.Assertions.assertThat(email.getVariables().get("isOffline")).isEqualTo(false);
        org.assertj.core.api.Assertions.assertThat(email.getVariables().get("isOnline")).isEqualTo(true);
        org.assertj.core.api.Assertions.assertThat(email.getVariables().get("eventId")).isEqualTo(targetEventId.toString());
        org.assertj.core.api.Assertions.assertThat(email.getVariables().get("waitingRoomUrl")).isEqualTo("https://example.test/events/" + targetEventId + "/room");

        ArgumentCaptor<NotificationEntity> notifCaptor = ArgumentCaptor.forClass(NotificationEntity.class);
        verify(notifications).save(notifCaptor.capture());
        NotificationEntity notif = notifCaptor.getValue();
        org.assertj.core.api.Assertions.assertThat(notif.getTitle()).isEqualTo("Đăng ký vé trực tuyến thành công");
        org.assertj.core.api.Assertions.assertThat(notif.getBody()).contains("phòng họp trực tuyến");
        org.assertj.core.api.Assertions.assertThat(notif.getData().get("isOnline")).isEqualTo(true);
        org.assertj.core.api.Assertions.assertThat(notif.getData().get("actionLabel")).isEqualTo("VÀO PHÒNG CHỜ");
    }

    @Test
    void ticketTransferredSendsEmailWithDynamicQrLink() {
        UUID eventId = UUID.randomUUID();
        when(inboxEvents.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1);
        var request = InternalEventRequest.builder().eventId(eventId).eventType("ticket.transferred")
                .payload(Map.of(
                        "dynamicQrUrl", "https://example.test/tickets/guest-view?t=PPL1.example",
                        "ticketCode", "TCK-VIP-8899",
                        "senderName", "Nguyễn Văn A",
                        "recipientEmail", "friend@example.test",
                        "recipientName", "Trần Thị B",
                        "eventTitle", "Concert Hà Nội 2026",
                        "venue", "Cung Điền Kinh",
                        "startDate", "2026-12-01 19:00"
                ))
                .build();

        service.accept(request);

        ArgumentCaptor<EmailRequest> emailCaptor = ArgumentCaptor.forClass(EmailRequest.class);
        verify(emails).queue(emailCaptor.capture());
        EmailRequest email = emailCaptor.getValue();
        org.assertj.core.api.Assertions.assertThat(email.getIdempotencyKey()).isEqualTo("ticket-transferred:TCK-VIP-8899:friend@example.test");
        org.assertj.core.api.Assertions.assertThat(email.getTemplate()).isEqualTo("ticket-transfer");
        org.assertj.core.api.Assertions.assertThat(email.getTo()).isEqualTo("friend@example.test");
        org.assertj.core.api.Assertions.assertThat(email.getSubject()).contains("Concert Hà Nội 2026").contains("Nguyễn Văn A");
        String qrUrl = (String) email.getVariables().get("dynamicQrUrl");
        org.assertj.core.api.Assertions.assertThat(qrUrl).isEqualTo("https://example.test/tickets/guest-view?t=PPL1.example");
    }

    @Test
    void duplicateTicketTransferQueuesOneEmail() {
        UUID eventId = UUID.randomUUID();
        when(inboxEvents.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1, 0);
        var request = InternalEventRequest.builder().eventId(eventId).eventType("ticket.transferred")
                .payload(Map.of("ticketCode", "TICKET-1", "recipientEmail", "friend@example.test",
                        "tokenVersion", 2, "dynamicQrUrl", "https://example.test/link-2")).build();

        service.accept(request);
        service.accept(request);

        verify(emails).queue(argThat(email -> email.getIdempotencyKey()
                .equals("ticket-transferred:TICKET-1:friend@example.test:v2")));
        verify(inboxEvents).incrementDelivery(eventId);
    }

    @Test
    void revokeEmailKeyFollowsTheTokenVersionNotTheClock() {
        when(inboxEvents.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1);
        for (int version : List.of(3, 5)) {
            service.accept(InternalEventRequest.builder().eventId(UUID.randomUUID()).eventType("ticket.revoked")
                    .payload(Map.of("ticketCode", "TICKET-1", "recipientEmail", "friend@example.test",
                            "tokenVersion", version)).build());
        }

        // Two revokes in the same second used to share one key and send one email.
        ArgumentCaptor<EmailRequest> captor = ArgumentCaptor.forClass(EmailRequest.class);
        verify(emails, times(2)).queue(captor.capture());
        org.assertj.core.api.Assertions.assertThat(captor.getAllValues()).extracting(EmailRequest::getIdempotencyKey)
                .containsExactly("ticket-revoked:TICKET-1:friend@example.test:v3",
                        "ticket-revoked:TICKET-1:friend@example.test:v5");
    }

    @Test
    void repeatedTransferToSameRecipientUsesVersionedKeysAndLinks() {
        when(inboxEvents.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1);
        for (int version : List.of(2, 4)) {
            service.accept(InternalEventRequest.builder().eventId(UUID.randomUUID()).eventType("ticket.transferred")
                    .payload(Map.of("ticketCode", "TICKET-1", "recipientEmail", "friend@example.test",
                            "tokenVersion", version, "dynamicQrUrl", "https://example.test/link-" + version)).build());
        }

        ArgumentCaptor<EmailRequest> captor = ArgumentCaptor.forClass(EmailRequest.class);
        verify(emails, times(2)).queue(captor.capture());
        var queued = captor.getAllValues();
        for (int i = 0; i < 2; i++) {
            int version = i == 0 ? 2 : 4;
            org.assertj.core.api.Assertions.assertThat(queued.get(i).getIdempotencyKey())
                    .isEqualTo("ticket-transferred:TICKET-1:friend@example.test:v" + version);
            org.assertj.core.api.Assertions.assertThat(queued.get(i).getVariables().get("dynamicQrUrl"))
                    .isEqualTo("https://example.test/link-" + version);
        }
    }

    @Test
    void ticketTransferredOnlineSendsEmailWithWaitingRoomLink() {
        UUID eventId = UUID.randomUUID();
        when(inboxEvents.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1);
        var request = InternalEventRequest.builder().eventId(eventId).eventType("ticket.transferred")
                .payload(Map.of(
                        "ticketCode", "TCK-ONL-1234",
                        "senderName", "Nguyễn Văn A",
                        "recipientEmail", "companion@example.test",
                        "recipientName", "Bạn Online",
                        "eventTitle", "Hội thảo AI Trực tuyến 2026",
                        "venue", "Phòng họp trực tuyến (Google Meet)",
                        "isOnline", true,
                        "startDate", "2026-12-05 09:00"
                ))
                .build();

        service.accept(request);

        ArgumentCaptor<EmailRequest> emailCaptor = ArgumentCaptor.forClass(EmailRequest.class);
        verify(emails, atLeastOnce()).queue(emailCaptor.capture());
        EmailRequest email = emailCaptor.getValue();
        org.assertj.core.api.Assertions.assertThat(email.getTemplate()).isEqualTo("ticket-transfer");
        org.assertj.core.api.Assertions.assertThat(email.getTo()).isEqualTo("companion@example.test");
        org.assertj.core.api.Assertions.assertThat(email.getSubject()).contains("quyền tham dự sự kiện trực tuyến");
        org.assertj.core.api.Assertions.assertThat(email.getVariables().get("isOnline")).isEqualTo(true);
        org.assertj.core.api.Assertions.assertThat(email.getVariables().get("waitingRoomUrl")).isEqualTo("https://example.test/events/" + eventId + "/room");
    }

    @Test
    void duplicateOtpEventQueuesOneEmailAndKeepsResendGenerationInKey() {
        UUID eventId = UUID.randomUUID();
        when(inboxEvents.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1, 0);
        // auth-service no longer sends a code, so the payload carries none; we mint it here.
        var request = InternalEventRequest.builder().eventId(eventId).eventType("auth.otp.requested")
                .payload(Map.of("email", "User@Example.test", "otpType", "registration", "generation", "g-2", "title", "Verify", "subject", "Verify", "expiryMinutes", 5)).build();
        when(otpChallenges.mint("User@Example.test", "registration", 5)).thenReturn(Optional.of("123456"));

        service.accept(request);
        service.accept(request);

        verify(otpChallenges, times(1)).mint("User@Example.test", "registration", 5);
        verify(emails).queue(argThat(email -> email.getIdempotencyKey().equals("auth-otp:registration:user@example.test:g-2")));
        verifyNoInteractions(notifications);
    }

    @Test
    void otpRequestInsideResendCooldownSendsNothing() {
        UUID eventId = UUID.randomUUID();
        when(inboxEvents.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1);
        var request = InternalEventRequest.builder().eventId(eventId).eventType("auth.otp.requested")
                .payload(Map.of("email", "User@Example.test", "otpType", "registration", "generation", "g-3", "expiryMinutes", 5)).build();
        // Empty means "a live challenge is too fresh to replace", so no second mail may go out.
        when(otpChallenges.mint(anyString(), anyString(), anyLong())).thenReturn(Optional.empty());

        service.accept(request);

        verifyNoInteractions(emails);
    }

    @Test
    void invitationUsesStableBusinessKeyAndNestedSnapshot() {
        UUID eventId = UUID.randomUUID();
        when(inboxEvents.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1);
        var request = InternalEventRequest.builder().eventId(eventId).eventType("invitation.created")
                .payload(Map.of(
                        "invitationId", "invite-1",
                        "token", "token-1",
                        "invitee", Map.of("email", "invitee@example.test"),
                        "event", Map.of("title", "Launch event"),
                        "inviteLink", "https://app.test/invitations/token-1"))
                .build();

        service.accept(request);

        verify(emails).queue(argThat(email ->
                email.getIdempotencyKey().equals("invitation-created:invite-1")
                        && email.getTo().equals("invitee@example.test")
                        && email.getTemplate().equals("invitation")));
    }

    @Test
    void fallbackInvitationUsesConfiguredFrontendUrl() {
        when(inboxEvents.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1);
        service.accept(InternalEventRequest.builder().eventId(UUID.randomUUID()).eventType("invitation.created")
                .payload(Map.of("inviteeEmail", "invitee@example.test", "token", "token-1")).build());
        verify(emails).queue(argThat(email -> "https://example.test/invitations/token-1".equals(email.getVariables().get("inviteLink"))));
    }

    @Test
    void duplicateWithdrawalEventFromPaymentQueuesOneResultEmail() {
        UUID eventId = UUID.randomUUID();
        UUID withdrawalId = UUID.randomUUID();
        UUID organizerId = UUID.randomUUID();
        when(inboxEvents.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1, 0);
        var request = InternalEventRequest.builder().eventId(eventId).eventType("withdrawal.processed")
                .payload(Map.of(
                        "requestId", withdrawalId.toString(),
                        "organizerId", organizerId.toString(),
                        "organizerEmail", "organizer@example.test",
                        "amount", 125000,
                        "bankName", "Bank",
                        "bankAccount", "123456",
                        "accountOwner", "Organizer",
                        "status", "COMPLETED",
                        "adminNote", "Transferred"))
                .build();

        service.accept(request);
        service.accept(request);

        verify(emails).queue(argThat(email ->
                email.getIdempotencyKey().equals("withdrawal-processed:" + withdrawalId)
                        && email.getTo().equals("organizer@example.test")
                        && email.getTemplate().equals("withdrawal-result")));
        verify(notifications).save(argThat(notification -> notification.getUserId().equals(organizerId)));
        verifyNoMoreInteractions(notifications, emails);
    }

    @Test
    void eventApprovedCreatesOrganizerNotificationAndQueuesEmail() {
        UUID eventId = UUID.randomUUID();
        UUID organizerId = UUID.randomUUID();
        when(inboxEvents.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1);
        var request = InternalEventRequest.builder()
                .eventId(eventId)
                .eventType("EventApproved")
                .payload(Map.of(
                        "eventId", eventId.toString(),
                        "organizerId", organizerId.toString(),
                        "title", "Summer Music Festival",
                        "organizerEmail", "organizer@example.test",
                        "organizerName", "Festival Org"))
                .build();

        service.accept(request);

        ArgumentCaptor<NotificationEntity> saved = ArgumentCaptor.forClass(NotificationEntity.class);
        verify(notifications).save(saved.capture());
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getUserId()).isEqualTo(organizerId);
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getType()).isEqualTo("EVENT_APPROVED");
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getTitle()).isEqualTo("Sự kiện đã được phê duyệt");

        verify(emails).queue(argThat(email -> email.getIdempotencyKey().equals("event-approved:" + eventId)
                && email.getTo().equals("organizer@example.test")
                && email.getTemplate().equals("event-approved")
                && "https://example.test/organizer/events".equals(email.getVariables().get("dashboardUrl"))));
    }

    @Test
    void ticketRevokedSendsEmailNotificationToPreviousRecipient() {
        UUID eventId = UUID.randomUUID();
        when(inboxEvents.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1);
        var request = InternalEventRequest.builder()
                .eventId(eventId)
                .eventType("ticket.revoked")
                .payload(Map.of(
                        "ticketCode", "TKT-REV-100",
                        "recipientEmail", "friend@example.test",
                        "recipientName", "Bạn Thân",
                        "senderName", "Chủ vé",
                        "eventTitle", "Concert Đêm Nhạc"))
                .build();

        service.accept(request);

        verify(emails).queue(argThat(email ->
                email.getTo().equals("friend@example.test")
                        && email.getTemplate().equals("ticket-revoked")
                        && "Concert Đêm Nhạc".equals(email.getVariables().get("eventTitle"))
                        && "TKT-REV-100".equals(email.getVariables().get("ticketCode"))));
    }
}
