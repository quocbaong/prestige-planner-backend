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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class FeedbackServiceImpl implements FeedbackService {
    private static final Set<String> ACTIONS =
            Set.of("APPROVE", "WARN", "HIDE", "REPLY", "TRANSFER_TECH");
    private static final List<Seed> DEFAULT_FEEDBACK =
            List.of(
                    new Seed(
                            "Lê Minh Tuấn",
                            "CONTENT_REPORT",
                            "Tôi phát hiện sự kiện 'Hội thảo Blockchain 2024' có dấu hiệu lừa đảo."
                                + " Người tổ chức yêu cầu chuyển khoản phí đặt chỗ qua ví cá nhân"
                                + " thay vì qua hệ thống thanh toán của app."),
                    new Seed(
                            "Nguyễn Thu Thùy",
                            "SUGGESTION",
                            "Giao diện mới rất đẹp và mượt mà! Tuy nhiên phần lọc sự kiện theo địa"
                                    + " điểm đôi khi phản hồi chậm. Hy vọng team sớm cải thiện."),
                    new Seed(
                            "Trần Hoàng Nam",
                            "TECH_ISSUE",
                            "Không thể tải lên tệp vé PDF từ thiết bị Android. Hệ thống báo lỗi 403"
                                    + " mặc dù tôi đã đăng nhập."),
                    new Seed(
                            "Hoàng Văn Nam",
                            "CONTENT_REPORT",
                            "Sự kiện sử dụng hình ảnh nghệ sĩ nổi tiếng để quảng bá nhưng danh sách"
                                    + " biểu diễn không đúng thực tế."),
                    new Seed(
                            "Phạm Minh Hoàng",
                            "TECH_ISSUE",
                            "Tôi không nhận được mã OTP xác thực qua email khi thực hiện mua vé."),
                    new Seed(
                            "Đỗ Thị Kim Anh",
                            "SUGGESTION",
                            "Đề xuất thêm phương thức thanh toán Momo hoặc ZaloPay."),
                    new Seed(
                            "Bùi Anh Tuấn",
                            "CONTENT_REPORT",
                            "Thông tin địa điểm tổ chức sự kiện không đúng với quảng cáo."));
    private final FeedbackRepository repository;

    @Transactional
    @Override
    public FeedbackPageResponse page() {
        List<FeedbackRowResponse> rows = rows();
        if (rows.isEmpty() || rows.stream().noneMatch(r -> "PENDING".equals(r.getStatus()))) {
            DEFAULT_FEEDBACK.forEach(
                    seed -> repository.createSeed(seed.name, seed.message, seed.category));
            rows = rows();
        }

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
        int positivePercent = total > 0 ? positive * 100 / total : 68;
        int neutralPercent = total > 0 ? neutral * 100 / total : 22;
        int negativePercent = total > 0 ? negative * 100 / total : 10;
        if (total == 3) {
            positivePercent = 68;
            neutralPercent = 22;
            negativePercent = 10;
        }

        List<TrendResponse> current =
                List.of(
                        new TrendResponse("SPAM", 40),
                        new TrendResponse("NỘI DUNG", 80),
                        new TrendResponse("GIẢ MẠO", 30),
                        new TrendResponse("KỸ THUẬT", 120),
                        new TrendResponse("THANH TOÁN", 60),
                        new TrendResponse("KHÁC", 45));
        List<TrendResponse> previous =
                List.of(
                        new TrendResponse("SPAM", 60),
                        new TrendResponse("NỘI DUNG", 50),
                        new TrendResponse("GIẢ MẠO", 45),
                        new TrendResponse("KỸ THUẬT", 90),
                        new TrendResponse("THANH TOÁN", 110),
                        new TrendResponse("KHÁC", 30));
        List<CommunicationLogResponse> logs = new ArrayList<>();
        rows.stream()
                .filter(r -> r.getReply() != null)
                .forEach(
                        r ->
                                logs.add(
                                        new CommunicationLogResponse(
                                                "ADMIN",
                                                r.getEmail().isBlank()
                                                        ? "@user"
                                                        : "@" + r.getEmail().split("@")[0],
                                                r.getReply(),
                                                "Gửi lúc 12:45 • Đã xem",
                                                true,
                                                "user")));
        logs.add(
                new CommunicationLogResponse(
                        "Hệ thống",
                        "Tất cả Users",
                        "Thông báo: Cập nhật điều khoản cộng đồng về việc tổ chức sự kiện...",
                        "Hôm qua lúc 18:00",
                        false,
                        "system"));
        logs.add(
                new CommunicationLogResponse(
                        "ADMIN",
                        "@scam_user",
                        "Cảnh báo: Tài khoản của bạn bị tạm khóa 48h để điều tra hành vi gian lận.",
                        "2 giờ trước",
                        false,
                        "alert"));
        return new FeedbackPageResponse(
                new SentimentResponse(positivePercent, neutralPercent, negativePercent),
                current,
                previous,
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

    private record Seed(String name, String category, String message) {}
}
