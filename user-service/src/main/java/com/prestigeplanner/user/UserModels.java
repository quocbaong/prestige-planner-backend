package com.prestigeplanner.user;

import java.util.List;
import java.util.UUID;

record UserResponse(UUID id,String email,String fullName,String role,Boolean isVerified,String phone,String website,String address) {}
record UpdateProfileRequest(String fullName,String phone,String website,String address) {}
record FeedbackActionRequest(UUID feedbackId,String actionType,String replyText) {}
record FeedbackPageResponse(SentimentDTO sentiment,List<TrendDTO> trendsThisMonth,List<TrendDTO> trendsLastMonth,List<FeedbackItemDTO> items,List<CommunicationLogDTO> logs) {}
record SentimentDTO(int positive,int neutral,int negative) {}
record TrendDTO(String category,int count) {}
record FeedbackItemDTO(UUID id,String name,String username,String avatarUrl,String category,String categoryLabel,String categoryColor,String timeText,String message,String status,String sentiment,String severity) {}
record CommunicationLogDTO(String sender,String receiver,String message,String timeText,boolean isRead,String logType) {}
