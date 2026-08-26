package com.prestigeplanner.auth.outbox;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.kafka.core.KafkaTemplate;

import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OutboxPublisherTest {
    @Test
    void otpIsPublishedOnlyToNotificationCommandsTopic() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        UUID eventId = UUID.randomUUID();
        UUID aggregateId = UUID.randomUUID();
        String payload = "{\"eventType\":\"auth.otp.requested\"}";
        when(jdbc.query(anyString(), any(RowMapper.class)))
                .thenReturn(Collections.singletonList(
                        new Object[] {eventId, "auth.otp.requested", aggregateId, payload}));
        when(kafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));

        new OutboxPublisher(jdbc, kafka, "identity-events", "notification-commands").publish();

        verify(kafka).send("notification-commands", aggregateId.toString(), payload);
        verify(kafka, never()).send(eq("identity-events"), anyString(), anyString());
        verify(jdbc).update(anyString(), eq(eventId));
    }

    @Test
    void identityEventIsNotPublishedToNotificationCommandsTopic() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        UUID eventId = UUID.randomUUID();
        UUID aggregateId = UUID.randomUUID();
        String payload = "{\"eventType\":\"UserRegistered\"}";
        when(jdbc.query(anyString(), any(RowMapper.class)))
                .thenReturn(Collections.singletonList(
                        new Object[] {eventId, "UserRegistered", aggregateId, payload}));
        when(kafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));

        new OutboxPublisher(jdbc, kafka, "identity-events", "notification-commands").publish();

        verify(kafka).send("identity-events", aggregateId.toString(), payload);
        verify(kafka, never()).send(eq("notification-commands"), anyString(), anyString());
    }
}
