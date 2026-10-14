package com.prestigeplanner.notification.kafka.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.notification.dto.InternalEventRequest;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record NotificationCommand(
        UUID eventId,
        String eventType,
        String schemaVersion,
        String occurredAt,
        String producer,
        String correlationId,
        UUID aggregateId,
        Map<String, Object> payload) {

    public InternalEventRequest toRequest() {
        return InternalEventRequest.builder()
                .eventId(eventId)
                .eventType(eventType)
                .correlationId(correlationId)
                .occurredAt(occurredAt == null ? null : Instant.parse(occurredAt))
                .payload(payload)
                .build();
    }

    public Object typedPayload(ObjectMapper mapper) {
        if (payload == null) return null;
        return switch (eventType == null ? "" : eventType.toLowerCase()) {
            case "auth.otp.requested" -> mapper.convertValue(payload, AuthOtpRequestedEvent.class);
            case "invitation.created" -> mapper.convertValue(payload, InvitationCreatedEvent.class);
            case "registration.confirmed" ->
                    mapper.convertValue(payload, RegistrationConfirmedEvent.class);
            case "withdrawal.processed" ->
                    mapper.convertValue(payload, WithdrawalProcessedEvent.class);
            case "eventapproved", "event.approved", "eventapprovedevent" ->
                    mapper.convertValue(payload, EventApprovedEvent.class);
            default -> payload;
        };
    }
}
