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
            if ("TICKET_CONFIRMED".equals(n.getType())) {
                boolean isOnline = n.getData() != null && Boolean.parseBoolean(String.valueOf(n.getData().get("isOnline")));
                action = isOnline ? "VÀO PHÒNG CHỜ" : "CHI TIẾT VÉ";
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
                    .id(n.getId()).type(uiType).title(n.getTitle()).description(n.getBody())
                    .time(time).date(n.getCreatedAt() == null ? "" : DATE.format(n.getCreatedAt()))
                    .location(location).actionLabel(action).unread(!n.isRead()).isNew(!n.isRead()).build();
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
