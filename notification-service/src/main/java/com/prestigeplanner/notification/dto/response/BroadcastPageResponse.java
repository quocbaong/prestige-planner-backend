package com.prestigeplanner.notification.dto;

import lombok.*;
import java.util.List;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class BroadcastPageResponse {
    private List<BroadcastHistoryDTO> history;
    private WeeklyPerformanceDTO stats;
    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class BroadcastHistoryDTO {
        private String type; private String title; private String sentAt; private String viewRate;
        private long reach; private long clicks; private String bounce; private String body;
    }
    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class WeeklyPerformanceDTO {
        private String totalReach; private String avgOpenRate; private String negativeFeedback;
        private int totalReachPercent; private int avgOpenRatePercent; private int negativeFeedbackPercent;
    }
}
