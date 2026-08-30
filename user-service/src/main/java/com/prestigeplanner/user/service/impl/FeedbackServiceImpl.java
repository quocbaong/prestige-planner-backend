package com.prestigeplanner.user.service.impl;

import com.prestigeplanner.user.dto.request.*;
import com.prestigeplanner.user.dto.response.*;
import com.prestigeplanner.user.dto.response.FeedbackRowResponse;
import com.prestigeplanner.user.repository.FeedbackRepository;
import com.prestigeplanner.user.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class FeedbackServiceImpl implements FeedbackService {
    private static final Set<String> ACTIONS =
            Set.of("APPROVE", "WARN", "HIDE", "REPLY", "TRANSFER_TECH");
    private final FeedbackRepository repository;

    @Transactional(readOnly = true)
    @Override
    public FeedbackPageResponse page() {
        List<FeedbackRowResponse> rows = rows();

        List<FeedbackItemResponse> items =
                rows.stream()
                        .map(
                                r ->
                                        new FeedbackItemResponse(
                                                r.getId(),
                                                r.getName(),
                                                r.getEmail().isBlank()
                                                        ? "@user"
                                                        : "@" + r.getEmail().split("@")[0],
                                                "https://avatar.vercel.sh/"
                                                        + r.getName()
                                                                .toLowerCase(Locale.ROOT)
                                                                .replaceAll("\\s+", "")
                                                        + ".png",
                                                r.getCategory(),
                                                label(r.getCategory()),
                                                color(r.getCategory()),
                                                timeText(r.getCreated()),
                                                r.getMessage(),
                                                r.getStatus(),
                                                sentiment(r.getCategory()),
                                                severity(r.getCategory())))
                        .toList();

        int positive =
                (int) items.stream().filter(i -> "Tích cực".equals(i.getSentiment())).count();
        int negative =
                (int) items.stream().filter(i -> "Tiêu cực".equals(i.getSentiment())).count();
        int neutral = items.size() - positive - negative;
        int total = items.size();
        int positivePercent = total > 0 ? positive * 100 / total : 0;
        int neutralPercent = total > 0 ? neutral * 100 / total : 0;
        int negativePercent = total > 0 ? negative * 100 / total : 0;

        List<CommunicationLogResponse> logs =
                rows.stream()
                        .filter(r -> r.getReply() != null)
                        .map(
                                r ->
                                        new CommunicationLogResponse(
                                                "ADMIN",
                                                r.getEmail().isBlank()
                                                        ? "@user"
                                                        : "@" + r.getEmail().split("@")[0],
                                                r.getReply(),
                                                timeText(r.getCreated()),
                                                true,
                                                "user"))
                        .toList();
        return new FeedbackPageResponse(
                new SentimentResponse(positivePercent, neutralPercent, negativePercent),
                List.of(),
                List.of(),
                items,
                logs);
    }

    @Override
    public void action(FeedbackActionRequest request) {
        if (request.getFeedbackId() == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "feedbackId is required");
        String action =
                request.getActionType() == null
                        ? ""
                        : request.getActionType().toUpperCase(Locale.ROOT);
        if (!ACTIONS.contains(action))
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Unsupported feedback action");
        int count = repository.resolve(request.getFeedbackId(), action, request.getReplyText());
        if (count == 0)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Feedback not found");
        return;
    }

    private List<FeedbackRowResponse> rows() {
        return repository.findRows();
    }

    private String timeText(Instant created) {
        long minutes = Math.max(0, Duration.between(created, Instant.now()).toMinutes());
        return minutes < 60
                ? Math.max(1, minutes) + " phút trước"
                : minutes < 1440 ? minutes / 60 + " giờ trước" : "Hôm nay";
    }

    private String label(String category) {
        return switch (category.toUpperCase(Locale.ROOT)) {
            case "TECH_ISSUE" -> "LỖI KỸ THUẬT";
            case "CONTENT_REPORT" -> "BÁO CÁO NỘI DUNG";
            default -> "ĐÓNG GÓP Ý KIẾN";
        };
    }

    private String color(String category) {
        return "CONTENT_REPORT".equalsIgnoreCase(category)
                ? "red"
                : "TECH_ISSUE".equalsIgnoreCase(category) ? "slate" : "blue";
    }

    private String sentiment(String category) {
        return "CONTENT_REPORT".equalsIgnoreCase(category)
                ? "Tiêu cực"
                : "TECH_ISSUE".equalsIgnoreCase(category) ? "Trung lập" : "Tích cực";
    }

    private String severity(String category) {
        return "CONTENT_REPORT".equalsIgnoreCase(category)
                ? "Cao"
                : "TECH_ISSUE".equalsIgnoreCase(category) ? "Trung bình" : "Thấp";
    }
}
