package com.prestigeplanner.user.dto.response;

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
public class FeedbackRowResponse {
    private UUID id;
    private String category;
    private String message;
    private String status;
    private String reply;
    private Instant created;
    private String name;
    private String email;
}
