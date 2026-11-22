package com.prestigeplanner.marketplace.kafka;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.marketplace.repository.ServicePackageRepository;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class VendorRoleRevokedConsumer {
    private final ObjectMapper json;
    private final ServicePackageRepository packages;

    public VendorRoleRevokedConsumer(ObjectMapper json, ServicePackageRepository packages) {
        this.json = json;
        this.packages = packages;
    }

    @KafkaListener(topics = "${prestigeplanner.marketplace.identity-events.topic:prestige-planner.identity.user.events.v1}",
            groupId = "${prestigeplanner.marketplace.identity-events.group:marketplace-service-identity-v1}")
    @Transactional
    public void consume(String raw) throws Exception {
        JsonNode event = json.readTree(raw);
        if (!"UserRoleChanged".equals(event.path("eventType").asText())) return;
        JsonNode payload = event.path("payload");
        if (!"ATTENDEE".equals(payload.path("role").asText())) return;
        String userId = payload.path("userId").asText("");
        if (userId.isBlank()) throw new IllegalArgumentException("Missing userId in role change event");
        packages.deactivateForVendor(userId);
    }
}
