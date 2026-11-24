package com.prestigeplanner.event.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OnlineConfigRequest {
    private String platform;
    private String meetingUrl;
    private String meetingId;
    private String passcode;
    private String accessInstructions;
    private Integer opensMinutesBefore;
}
