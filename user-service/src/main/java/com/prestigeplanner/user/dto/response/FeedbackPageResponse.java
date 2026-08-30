package com.prestigeplanner.user.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FeedbackPageResponse {
    private SentimentResponse sentiment;

    private List<TrendResponse> trendsThisMonth;

    private List<TrendResponse> trendsLastMonth;

    private List<FeedbackItemResponse> items;

    private List<CommunicationLogResponse> logs;
}
