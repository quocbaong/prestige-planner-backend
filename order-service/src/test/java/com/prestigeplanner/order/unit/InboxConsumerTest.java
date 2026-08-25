package com.prestigeplanner.order.unit;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.prestigeplanner.order.config.*;
import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;
import com.prestigeplanner.order.kafka.consumer.InboxConsumer;
import com.prestigeplanner.order.service.*;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

class InboxConsumerTest {
    @Test
    void duplicateDeliveryCreatesOneSideEffect() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(startsWith("INSERT INTO inbox_event"), any(), any(), any()))
                .thenReturn(1, 0);
        InboxConsumer consumer = new InboxConsumer(jdbc);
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

        verify(jdbc, times(1))
                .update(startsWith("INSERT INTO sample_order_side_effect"), any(), any(), any());
        verify(jdbc, times(1))
                .update(startsWith("UPDATE inbox_event SET delivery_count"), eq(eventId));
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
