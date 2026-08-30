package com.prestigeplanner.notification.dto;

import lombok.*;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class InternalEventRequest {
    private UUID eventId;
    private String eventType;
    private String correlationId;
    private Instant occurredAt;
    private Map<String, Object> payload;
}
