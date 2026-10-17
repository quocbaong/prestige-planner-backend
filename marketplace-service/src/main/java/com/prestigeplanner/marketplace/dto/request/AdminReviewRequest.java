package com.prestigeplanner.marketplace.dto.request;

import lombok.*;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdminReviewRequest {
    private String adminNote;
    private String reason;
}
