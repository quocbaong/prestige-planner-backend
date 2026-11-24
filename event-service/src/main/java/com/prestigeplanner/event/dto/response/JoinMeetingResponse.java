package com.prestigeplanner.event.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class JoinMeetingResponse {
    private String meetingToken;
    private UUID eventId;
    private String eventTitle;
    private String platform;
    private String meetingUrl;
    private String meetingId;
    private String passcode;
    private String accessInstructions;
    private Integer opensMinutesBefore;
    private Instant checkedInAt;
    private int expiresInSeconds;
    private String sessionId;
    private String message;
}
