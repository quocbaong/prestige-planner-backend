package com.prestigeplanner.event.dto.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class InvitationResponse {
    private UUID id, eventId;
    private String eventTitle, email, token, status;
    private Instant sentAt, respondedAt, createdAt;
}
