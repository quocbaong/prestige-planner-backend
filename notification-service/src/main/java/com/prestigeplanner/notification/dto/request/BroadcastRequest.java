package com.prestigeplanner.notification.dto;

import lombok.*;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class BroadcastRequest {
    private String title;
    private String type;
    private String target;
    private String body;
    private String scheduleOption;
    private String scheduleTime;
}
