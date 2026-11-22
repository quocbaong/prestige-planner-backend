package com.prestigeplanner.user.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.user.entity.UserOutboxEvent;
import com.prestigeplanner.user.kafka.producer.UserOutboxPublisher;
import com.prestigeplanner.user.notification.NotificationCommandPayload;
import com.prestigeplanner.user.notification.NotificationCommandTypes;
import com.prestigeplanner.user.notification.NotificationCommandWriter;
import com.prestigeplanner.user.repository.UserOutboxRepository;
import com.prestigeplanner.user.repository.UserProfileRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class UserOutboxTest {
    @Test
    void publishesClaimedEventsAndRecordsFailures() {
        UserOutboxRepository outbox = mock(UserOutboxRepository.class);
        @SuppressWarnings("unchecked") KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        var event = UserOutboxEvent.builder().eventId(UUID.randomUUID()).aggregateId(UUID.randomUUID())
                .payload(new ObjectMapper().createObjectNode().put("test", true)).build();
        when(outbox.claimBatch(anyString(), eq(10), any(Instant.class), eq(50))).thenReturn(List.of(event));
        when(kafka.send(anyString(), anyString(), anyString())).thenReturn(CompletableFuture.completedFuture(null),
                CompletableFuture.failedFuture(new IllegalStateException("broker unavailable")));
        when(outbox.markPublished(any(), anyString())).thenReturn(1);
        when(outbox.recordFailure(any(), anyString(), anyString())).thenReturn(1);
        var publisher = new UserOutboxPublisher(outbox, kafka, "prestige.notification.commands.v1", 50, 10, 300000, "test", 30);
        publisher.publish();
        publisher.publish();
        verify(kafka, times(2)).send("prestige.notification.commands.v1", event.getAggregateId().toString(), event.getPayload().toString());
        verify(outbox).markPublished(eq(event.getEventId()), startsWith("test-"));
        verify(outbox).recordFailure(eq(event.getEventId()), startsWith("test-"), contains("broker unavailable"));
    }

    @Test
    void writesEnvelopeAndRecipientContract() throws Exception {
        UserOutboxRepository outbox = mock(UserOutboxRepository.class);
        ObjectMapper mapper = new ObjectMapper();
        UUID requestId = UUID.randomUUID(), userId = UUID.randomUUID();
        new NotificationCommandWriter(outbox, mapper).append(NotificationCommandTypes.UPGRADE_SUBMITTED, requestId,
                new NotificationCommandPayload(requestId, userId, "a@example.test", "Name", "VENDOR", null, false, false));
        ArgumentCaptor<UUID> id = ArgumentCaptor.forClass(UUID.class);
        ArgumentCaptor<String> value = ArgumentCaptor.forClass(String.class);
        verify(outbox).append(id.capture(), eq("upgrade.submitted"), eq(requestId), value.capture());
        var json = mapper.readTree(value.getValue());
        assertThat(json.path("eventId").asText()).isEqualTo(id.getValue().toString());
        assertThat(json.path("eventType").asText()).isEqualTo("upgrade.submitted");
        assertThat(json.path("schemaVersion").asText()).isEqualTo("v1");
        assertThat(Instant.parse(json.path("occurredAt").asText())).isNotNull();
        assertThat(json.path("producer").asText()).isEqualTo("user-service");
        assertThat(json.path("correlationId").asText()).isNotBlank();
        assertThat(json.path("aggregateId").asText()).isEqualTo(requestId.toString());
        var body = json.path("payload");
        assertThat(body.path("requestId").asText()).isEqualTo(requestId.toString());
        assertThat(body.path("userId").asText()).isEqualTo(userId.toString());
        assertThat(body.path("email").asText()).isEqualTo("a@example.test");
        assertThat(body.path("fullName").asText()).isEqualTo("Name");
        assertThat(body.path("role").asText()).isEqualTo("VENDOR");
        assertThat(body.has("adminNote")).isTrue();
        assertThat(body.path("notifyApplicant").asBoolean()).isTrue();
        assertThat(body.path("notifyAdmins").asBoolean()).isTrue();
    }

    @Test
    void adminRecipientsUseRoleFilter() {
        UserProfileRepository users = mock(UserProfileRepository.class, CALLS_REAL_METHODS);
        when(users.findRecipientViewsByRole("ADMIN")).thenReturn(List.of());
        users.notificationRecipients("ADMIN");
        verify(users).findRecipientViewsByRole("ADMIN");
        verify(users, never()).findAllRecipientViews();
    }
}
