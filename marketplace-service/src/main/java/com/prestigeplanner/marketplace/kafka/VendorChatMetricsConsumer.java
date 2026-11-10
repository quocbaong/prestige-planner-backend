package com.prestigeplanner.marketplace.kafka;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.marketplace.repository.VendorChatMetricsRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@ConditionalOnProperty(name = "prestigeplanner.marketplace.chat-metrics.enabled", havingValue = "true")
public class VendorChatMetricsConsumer {
    private final ObjectMapper json;
    private final VendorChatMetricsRepository metrics;

    public VendorChatMetricsConsumer(ObjectMapper json, VendorChatMetricsRepository metrics) {
        this.json = json;
        this.metrics = metrics;
    }

    @KafkaListener(topics = "${prestigeplanner.marketplace.chat-metrics.topic:prestige-planner.chat.events.v1}",
            groupId = "${prestigeplanner.marketplace.chat-metrics.group:marketplace-chat-metrics-v1}",
            containerFactory = "chatMetricsKafkaListenerContainerFactory")
    @Transactional
    public void consume(String raw) throws Exception {
        JsonNode event = json.readTree(raw);
        if (!"VendorChatMetricsUpdated".equals(event.path("eventType").asText())) return;
        JsonNode payload = event.path("payload");
        String vendor = payload.path("vendorId").asText("");
        long version = payload.path("version").asLong(-1);
        double rate = payload.path("responseRate").asDouble(Double.NaN);
        JsonNode avg = payload.path("avgResponseMinutes");
        Integer average = avg.isNull() ? null : avg.isIntegralNumber() ? avg.intValue() : -1;
        if (vendor.isBlank() || vendor.length() > 64 || version < 1 || !Double.isFinite(rate) || rate < 0 || rate > 100 ||
                (average != null && (average < 0 || average > 1440))) throw new IllegalArgumentException("Invalid vendor chat metrics event");
        metrics.updateIfNewer(vendor, version, rate, average);
    }
}
