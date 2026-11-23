package com.prestigeplanner.event.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OnlineConfigResponse {
    private String platform;
    private String meetingUrl;
    private String meetingId;
    private String passcode;
    private String accessInstructions;
    private Integer opensMinutesBefore;
    private Instant opensAt;
}
