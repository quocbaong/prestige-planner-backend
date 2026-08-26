package com.prestigeplanner.order.unit;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.prestigeplanner.order.entity.SampleOrderSideEffect;
import com.prestigeplanner.order.kafka.consumer.InboxConsumer;
import com.prestigeplanner.order.repository.InboxEventRepository;
import com.prestigeplanner.order.repository.SampleOrderSideEffectRepository;
import com.prestigeplanner.order.service.*;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

class InboxConsumerTest {
    @Test
    void duplicateDeliveryCreatesOneSideEffect() {
        InboxEventRepository inbox = mock(InboxEventRepository.class);
        SampleOrderSideEffectRepository sideEffects = mock(SampleOrderSideEffectRepository.class);
        when(inbox.insertIfAbsent(any(), any(), any()))
                .thenReturn(1, 0);
        InboxConsumer consumer = new InboxConsumer(inbox, sideEffects);
        UUID eventId = UUID.randomUUID();
        RecordHeaders headers = new RecordHeaders();
        headers.add("eventId", bytes(eventId.toString()));
        headers.add("eventType", bytes("order.created"));
        headers.add("correlationId", bytes("corr-1"));
        headers.add(
                "traceparent", bytes("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"));
        ConsumerRecord<String, String> record =
                new ConsumerRecord<>(
                        SampleOrderService.TOPIC,
                        0,
                        0L,
                        UUID.randomUUID().toString(),
                        "{\"orderId\":\"sample\"}");
        headers.forEach(header -> record.headers().add(header));

        consumer.consume(record);
        consumer.consume(record);

        verify(sideEffects, times(1)).save(any(SampleOrderSideEffect.class));
        verify(inbox, times(1)).incrementDeliveryCount(eq(eventId));
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
