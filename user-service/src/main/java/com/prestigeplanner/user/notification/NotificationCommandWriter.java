package com.prestigeplanner.user.notification;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.prestigeplanner.user.repository.UserOutboxRepository;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

@Component
public class NotificationCommandWriter {
    private final UserOutboxRepository outbox;
    private final ObjectMapper json;

    public NotificationCommandWriter(UserOutboxRepository outbox, ObjectMapper json) {
        this.outbox = outbox;
        this.json = json;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void append(String type, UUID aggregateId, NotificationCommandPayload payload) {
        boolean applicant = NotificationCommandTypes.notifyApplicant(type);
        boolean admins = NotificationCommandTypes.notifyAdmins(type);
        UUID eventId = UUID.randomUUID();
        String correlationId = MDC.get("correlationId");
        if (correlationId == null || correlationId.isBlank()) correlationId = eventId.toString();
        ObjectNode envelope = json.createObjectNode();
        envelope.put("eventId", eventId.toString());
        envelope.put("eventType", type);
        envelope.put("schemaVersion", "v1");
        envelope.put("occurredAt", Instant.now().toString());
        envelope.put("producer", "user-service");
        envelope.put("correlationId", correlationId);
        envelope.put("aggregateId", aggregateId.toString());
        ObjectNode body = json.valueToTree(payload);
        body.put("notifyApplicant", applicant);
        body.put("notifyAdmins", admins);
        envelope.set("payload", body);
        try {
            outbox.append(eventId, type, aggregateId, json.writeValueAsString(envelope));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize notification command", e);
        }
    }
}
