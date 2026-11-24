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
public class LiveEventAccessResponse {
    private LiveAccessStatus status;
    private UUID eventId;
    private String eventTitle;
    private String platform;
    private Instant startDate;
    private Instant opensAt;
    private Integer opensMinutesBefore;
    private String ticketCode;
    private Boolean checkedIn;
    private String activeSessionId;
    private String message;
}
