package com.prestigeplanner.notification.messaging;

import com.prestigeplanner.notification.kafka.consumer.AuthOtpRequestedConsumer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.notification.service.NotificationEventService;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.*;

class AuthOtpRequestedConsumerTest {
    @Test
    void consumesOnlySupportedNotificationEvents() {
        NotificationEventService events = mock(NotificationEventService.class);
        AuthOtpRequestedConsumer consumer = new AuthOtpRequestedConsumer(new ObjectMapper(), events);

        consumer.onMessage("{\"eventType\":\"UserRegistered\"}");
        verifyNoInteractions(events);

        consumer.onMessage("{\"eventId\":\"00000000-0000-0000-0000-000000000001\",\"eventType\":\"auth.otp.requested\",\"correlationId\":\"c1\",\"payload\":{\"email\":\"a@example.test\",\"otp\":\"123456\"}}");
        consumer.onMessage("{\"eventId\":\"00000000-0000-0000-0000-000000000002\",\"eventType\":\"registration.confirmed\",\"payload\":{}}");
        verify(events).accept(argThat(event -> "auth.otp.requested".equals(event.getEventType())));
        verify(events).accept(argThat(event -> "registration.confirmed".equals(event.getEventType())));
    }
}
