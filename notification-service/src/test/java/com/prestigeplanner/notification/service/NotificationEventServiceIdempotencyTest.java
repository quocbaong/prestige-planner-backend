package com.prestigeplanner.notification.service;

import com.prestigeplanner.notification.dto.InternalEventRequest;
import com.prestigeplanner.notification.repository.InboxEventRepository;
import com.prestigeplanner.notification.repository.NotificationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import com.prestigeplanner.notification.entity.NotificationEntity;
import org.mockito.ArgumentCaptor;

import java.util.UUID;
import java.util.Map;
import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class NotificationEventServiceIdempotencyTest {
    @Mock InboxEventRepository inboxEvents;
    @Mock NotificationRepository notifications;
    @Mock EmailDeliveryService emails;
    @InjectMocks NotificationEventService service;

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
    void duplicateOtpEventQueuesOneEmailAndKeepsResendGenerationInKey() {
        UUID eventId = UUID.randomUUID();
        when(inboxEvents.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1, 0);
        var request = InternalEventRequest.builder().eventId(eventId).eventType("auth.otp.requested")
                .payload(Map.of("email", "User@Example.test", "otp", "123456", "otpType", "registration", "generation", "g-2", "title", "Verify", "subject", "Verify", "expiryMinutes", 5)).build();

        service.accept(request);
        service.accept(request);

        verify(emails).queue(argThat(email -> email.getIdempotencyKey().equals("auth-otp:registration:user@example.test:g-2")));
        verifyNoInteractions(notifications);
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
    void duplicateWithdrawalEventFromPaymentQueuesOneResultEmail() {
        UUID eventId = UUID.randomUUID();
        UUID withdrawalId = UUID.randomUUID();
        when(inboxEvents.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1, 0);
        var request = InternalEventRequest.builder().eventId(eventId).eventType("withdrawal.processed")
                .payload(Map.of(
                        "requestId", withdrawalId.toString(),
                        "organizerId", UUID.randomUUID().toString(),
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
        verifyNoInteractions(notifications);
    }
}
