package com.prestigeplanner.notification.messaging;

import com.prestigeplanner.notification.kafka.consumer.NotificationCommandConsumer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.notification.service.NotificationEventService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.support.Acknowledgment;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class NotificationCommandConsumerTest {
    @Mock NotificationEventService events;
    @Mock Acknowledgment acknowledgment;

    @Test
    void acknowledgesOnlyAfterTransactionalEventServiceReturns() throws Exception {
        NotificationCommandConsumer consumer = new NotificationCommandConsumer(new ObjectMapper(), events);
        UUID eventId = UUID.randomUUID();

        consumer.onMessage("""
                {"eventId":"%s","eventType":"auth.otp.requested","payload":{"email":"a@test"}}
                """.formatted(eventId), acknowledgment);

        verify(events).accept(any());
        verify(acknowledgment).acknowledge();
    }

    @Test
    void malformedCommandIsNotAcknowledged() {
        NotificationCommandConsumer consumer = new NotificationCommandConsumer(new ObjectMapper(), events);

        assertThatThrownBy(() -> consumer.onMessage("{\"eventType\":\"auth.otp.requested\"}", acknowledgment))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(events, acknowledgment);
    }
}
