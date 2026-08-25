package com.prestigeplanner.user.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FeedbackActionRequest {
    private UUID feedbackId;

    private String actionType;

    private String replyText;
}
