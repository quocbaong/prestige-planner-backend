package com.prestigeplanner.notification.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.notification.kafka.consumer.EventApprovedConsumer;
import com.prestigeplanner.notification.service.NotificationEventService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.support.Acknowledgment;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class EventApprovedConsumerTest {
    @Mock NotificationEventService events;
    @Mock Acknowledgment acknowledgment;

    @Test
    void consumesEventApprovedAndAcknowledges() throws Exception {
        EventApprovedConsumer consumer = new EventApprovedConsumer(new ObjectMapper(), events);
        UUID eventId = UUID.randomUUID();
        UUID organizerId = UUID.randomUUID();

        consumer.onMessage("""
                {"eventId":"%s","eventType":"EventApproved","payload":{"eventId":"%s","organizerId":"%s","title":"Tech Expo 2026"}}
                """.formatted(eventId, eventId, organizerId), acknowledgment);

        verify(events).accept(argThat(req ->
                req.getEventId().equals(eventId)
                        && req.getEventType().equals("EventApproved")
                        && "Tech Expo 2026".equals(req.getPayload().get("title"))));
        verify(acknowledgment).acknowledge();
    }

    @Test
    void ignoresUnrelatedEventTypes() throws Exception {
        EventApprovedConsumer consumer = new EventApprovedConsumer(new ObjectMapper(), events);
        UUID eventId = UUID.randomUUID();

        consumer.onMessage("""
                {"eventId":"%s","eventType":"other.unrelated.event","payload":{}}
                """.formatted(eventId), acknowledgment);

        verifyNoInteractions(events);
        verify(acknowledgment).acknowledge();
    }
}
