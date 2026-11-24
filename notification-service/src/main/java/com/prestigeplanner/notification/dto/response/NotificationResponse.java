package com.prestigeplanner.notification.dto;

import lombok.*;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.UUID;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class NotificationResponse {
    private UUID id;
    private String type;
    private String title;
    private String description;
    private String time;
    private String date;
    private String location;
    private String actionLabel;
    private java.util.Map<String, Object> data;
    private boolean unread;
    @JsonProperty("isNew")
    private boolean isNew;
}
