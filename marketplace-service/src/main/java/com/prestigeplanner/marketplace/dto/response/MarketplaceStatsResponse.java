package com.prestigeplanner.marketplace.dto.response;

import lombok.*;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MarketplaceStatsResponse {
    private long total;
    private long pending;
    private long active;
    private long paused;
    private long revision;
    private long rejected;
    private long totalBookings;
}
