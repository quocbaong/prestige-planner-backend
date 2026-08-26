package com.prestigeplanner.order.kafka.consumer;

import com.prestigeplanner.order.entity.SampleOrderSideEffect;
import com.prestigeplanner.order.repository.InboxEventRepository;
import com.prestigeplanner.order.repository.SampleOrderSideEffectRepository;
import com.prestigeplanner.order.service.SampleOrderService;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "prestigeplanner.sample-flow.enabled", havingValue = "true")
public class InboxConsumer {
    private final InboxEventRepository inboxEvents;
    private final SampleOrderSideEffectRepository sideEffects;

    public InboxConsumer(
            InboxEventRepository inboxEvents,
            SampleOrderSideEffectRepository sideEffects) {
        this.inboxEvents = inboxEvents;
        this.sideEffects = sideEffects;
    }

    @KafkaListener(topics = SampleOrderService.TOPIC, groupId = "order-sample-inbox")
    @Transactional
    public void consume(ConsumerRecord<String, String> record) {
        String eventIdHeader = header(record, "eventId");
        UUID eventId = UUID.fromString(eventIdHeader);
        String eventType = header(record, "eventType");
        String correlationId = header(record, "correlationId");
        MDC.put("correlationId", correlationId);
        try {
            if (inboxEvents.insertIfAbsent(eventId, eventType, correlationId) == 0) {
                inboxEvents.incrementDeliveryCount(eventId);
                org.slf4j.LoggerFactory.getLogger(InboxConsumer.class)
                        .info("phase2 inbox duplicate ignored eventId={}", eventId);
                return;
            }
            UUID orderId = UUID.fromString(record.key());
            sideEffects.save(SampleOrderSideEffect.builder()
                    .sourceEventId(eventId)
                    .orderId(orderId)
                    .effect("ORDER_CREATED_CONSUMED")
                    .build());
            org.slf4j.LoggerFactory.getLogger(InboxConsumer.class)
                    .info(
                            "phase2 inbox side effect applied eventId={} orderId={}",
                            eventId, orderId);
        } finally {
            MDC.remove("correlationId");
        }
    }

    private String header(ConsumerRecord<String, String> record, String name) {
        var header = record.headers().lastHeader(name);
        return header == null ? "" : new String(header.value(), StandardCharsets.UTF_8);
    }
}
