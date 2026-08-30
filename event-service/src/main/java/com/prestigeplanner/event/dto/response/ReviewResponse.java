package com.prestigeplanner.event.dto.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ReviewResponse {
    private UUID id, eventId, userId;
    private String eventTitle, eventBannerUrl, userName, comment;
    private BigDecimal rating;
    private Instant createdAt;
}
