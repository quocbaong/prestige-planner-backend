package com.prestigeplanner.event.dto.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class EventSummaryResponse {
    private UUID id;
    private String title, slug, shortDesc, category, status, bannerUrl, thumbnailUrl, venue, city;
    private Boolean isApproved, isPendingApproval, isSalesActive;
    private Instant startDate, endDate, publishedAt, createdAt;
    private Integer currentAttendees, maxAttendees;
    private BigDecimal revenue;
    private BigDecimal minPrice, maxPrice;
    private List<TicketTypeResponse> ticketTypes;
    private Boolean isOnline;
    private String eventFormat;
    private String onlinePlatform;
    private Boolean hasSeatMap;
}
