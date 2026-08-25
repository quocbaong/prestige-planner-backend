package com.prestigeplanner.user.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CommunicationLogResponse {
    private String sender;

    private String receiver;

    private String message;

    private String timeText;

    private boolean isRead;

    private String logType;
}
