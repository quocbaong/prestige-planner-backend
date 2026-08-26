package com.prestigeplanner.notification.dto;

import lombok.*;
import java.util.Map;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class EmailRequest {
    private String idempotencyKey;
    private String to;
    private String subject;
    private String template;
    private Map<String, Object> variables;
}
