package com.prestigeplanner.user.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FeedbackItemResponse {
    private UUID id;

    private String name;

    private String username;

    private String avatarUrl;

    private String category;

    private String categoryLabel;

    private String categoryColor;

    private String timeText;

    private String message;

    private String status;

    private String sentiment;

    private String severity;
}
