package com.prestigeplanner.notification.service;

import com.prestigeplanner.notification.entity.NotificationEntity;
import com.prestigeplanner.notification.repository.NotificationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
public class NotificationQueryService {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd 'Th'M, yyyy").withZone(ZoneId.systemDefault());
    private final NotificationRepository notifications;

    public NotificationQueryService(NotificationRepository notifications) { this.notifications = notifications; }

    @Transactional(readOnly = true)
    public List<com.prestigeplanner.notification.dto.NotificationResponse> list(UUID userId) {
        Instant now = Instant.now();
        return notifications.findByUserIdOrderByCreatedAtDesc(userId).stream().map(n -> {
            String uiType = switch (n.getType()) {
                case "EVENT_UPDATE", "WITHDRAWAL_UPDATE" -> "update";
                case "TICKET_CONFIRMED", "PAYMENT_SUCCESS", "SERVICE_APPROVED", "EVENT_APPROVED" -> "approval";
                case "SERVICE_REVISION" -> "revision";
                case "SERVICE_REJECTED" -> "reject";
                case "SERVICE_SUBMITTED" -> "service";
                default -> "reminder";
            };
            String location = null;
            String action = null;
            String title = n.getTitle();
            String description = n.getBody();
            if ("TICKET_CONFIRMED".equals(n.getType())) {
                boolean isOnline = (n.getData() != null && Boolean.parseBoolean(String.valueOf(n.getData().get("isOnline"))))
                        || (title != null && (title.toLowerCase(Locale.ROOT).contains("trực tuyến") || title.toLowerCase(Locale.ROOT).contains("online")))
                        || (description != null && (description.toLowerCase(Locale.ROOT).contains("trực tuyến") || description.toLowerCase(Locale.ROOT).contains("hội thảo ai")));
                action = isOnline ? "VÀO PHÒNG CHỜ" : "CHI TIẾT VÉ";
                if (isOnline) {
                    if (title != null && !title.toLowerCase(Locale.ROOT).contains("trực tuyến")) {
                        title = title.replace("Đăng ký vé thành công", "Đăng ký vé trực tuyến thành công")
                                     .replace("Đăng ký vé mới", "Đăng ký vé trực tuyến mới");
                    }
                    if (description != null && description.contains("Vé điện tử và mã QR")) {
                        description = description.replace("Vé điện tử và mã QR đã được tạo sẵn trong tài khoản của bạn.",
                                "Quyền tham dự phòng chờ sự kiện đã sẵn sàng trong tài khoản của bạn.");
                    }
                }
            }
            else if ("SERVICE_APPROVED".equals(n.getType())) action = "XEM DỊCH VỤ";
            else if ("SERVICE_REVISION".equals(n.getType())) action = "BỔ SUNG THÔNG TIN";
            else if ("SERVICE_REJECTED".equals(n.getType())) action = "CHI TIẾT";
            else if ("SERVICE_SUBMITTED".equals(n.getType())) action = "KIỂM DUYỆT";
            if (n.getData() != null) {
                if (n.getData().containsKey("location")) { location = String.valueOf(n.getData().get("location")); uiType = "location"; action = "XEM BẢN ĐỒ"; }
                if (n.getData().containsKey("actionLabel")) action = String.valueOf(n.getData().get("actionLabel"));
            }
            long mins = n.getCreatedAt() == null ? 0 : Math.max(0, Duration.between(n.getCreatedAt(), now).toMinutes());
            String time = n.getCreatedAt() == null ? "Hôm nay" : mins < 60 ? Math.max(1, mins) + " phút trước" : mins < 1440 ? (mins / 60) + " giờ trước" : DATE.format(n.getCreatedAt());
            return com.prestigeplanner.notification.dto.NotificationResponse.builder()
                    .id(n.getId()).type(uiType).title(title).description(description)
                    .time(time).date(n.getCreatedAt() == null ? "" : DATE.format(n.getCreatedAt()))
                    .location(location).actionLabel(action).data(n.getData()).unread(!n.isRead()).isNew(!n.isRead()).build();
        }).toList();
    }

    @Transactional
    public boolean markRead(UUID userId, UUID id) {
        return notifications.findByIdAndUserId(id, userId).map(n -> {
            if (!n.isRead()) { n.setRead(true); n.setReadAt(Instant.now()); }
            return true;
        }).orElse(false);
    }

    @Transactional
    public int markAllRead(UUID userId) { return notifications.markAllRead(userId, Instant.now()); }
}
