package com.prestigeplanner.notification.service;

import com.prestigeplanner.notification.dto.BroadcastPageResponse;
import com.prestigeplanner.notification.dto.BroadcastRequest;
import com.prestigeplanner.notification.entity.BroadcastEntity;
import com.prestigeplanner.notification.entity.NotificationEntity;
import com.prestigeplanner.notification.repository.BroadcastRepository;
import com.prestigeplanner.notification.repository.NotificationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
public class BroadcastService {
    private final BroadcastRepository broadcasts;
    private final NotificationRepository notifications;
    private final UserDirectoryClient users;

    public BroadcastService(BroadcastRepository broadcasts, NotificationRepository notifications,
                             UserDirectoryClient users) {
        this.broadcasts = broadcasts;
        this.notifications = notifications;
        this.users = users;
    }

    @Transactional(readOnly = true)
    public BroadcastPageResponse page() {
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("HH:mm - dd/MM/yyyy");
        List<HistoryItem> rows = new ArrayList<>();

        for (BroadcastEntity broadcast : safe(broadcasts.findAllByOrderByCreatedAtDesc())) {
            long reach = notifications.countBySourceEventId(broadcast.getId());
            long read = notifications.countBySourceEventIdAndIsReadTrue(broadcast.getId());
            rows.add(new HistoryItem(history(
                    "SYSTEM".equals(broadcast.getTargetGroup()) ? "Bảo trì" : "Tin tức",
                    broadcast.getTitle(), broadcast.getSentAt(), formatter, reach, read, broadcast.getMessage()), read, broadcast.getSentAt()));
        }

        // Legacy notifications were not reliably linked to broadcasts. Keep their
        // historical aggregate visible instead of pretending source_event_id is complete.
        for (NotificationRepository.LegacyBroadcastHistoryProjection legacy : safe(notifications.findLegacyBroadcastHistory())) {
            rows.add(new HistoryItem(history(
                    "SYSTEM".equals(legacy.getType()) ? "Bảo trì" : "Tin tức",
                    legacy.getTitle(), legacy.getSentAt(), formatter, legacy.getReach(), legacy.getReadCount(), legacy.getBody()),
                    legacy.getReadCount(), legacy.getSentAt()));
        }

        List<BroadcastPageResponse.BroadcastHistoryDTO> history = rows.stream()
                .sorted((left, right) -> {
                    if (left.sentAt() == null && right.sentAt() == null) return 0;
                    if (left.sentAt() == null) return 1;
                    if (right.sentAt() == null) return -1;
                    return right.sentAt().compareTo(left.sentAt());
                })
                .map(HistoryItem::value)
                .toList();
        long totalReach = rows.stream().mapToLong(HistoryItem::reach).sum();
        long totalRead = rows.stream().mapToLong(HistoryItem::read).sum();
        double openRate = totalReach == 0 ? 0.0 : totalRead * 100.0 / totalReach;
        return BroadcastPageResponse.builder().history(history)
                .stats(BroadcastPageResponse.WeeklyPerformanceDTO.builder()
                        .totalReach(String.valueOf(totalReach))
                        .avgOpenRate(String.format(Locale.ROOT, "%.1f%%", openRate))
                        .negativeFeedback("0.0%")
                        .totalReachPercent(0)
                        .avgOpenRatePercent((int) Math.round(openRate))
                        .negativeFeedbackPercent(0)
                        .build())
                .build();
    }

    @Transactional
    public void send(BroadcastRequest request, UUID senderId) {
        if (senderId == null) throw new IllegalArgumentException("sender identity is required");
        String type = fold(request.getType()).contains("bao tri") ? "SYSTEM" : "BROADCAST";
        String target = normalizeTarget(request.getTarget());
        UUID broadcastId = UUID.randomUUID();
        Instant now = Instant.now();

        // Do not convert a User Service failure into an empty, successful broadcast.
        List<UserDirectoryClient.Recipient> recipients = users.recipients(target);
        Map<UUID, UserDirectoryClient.Recipient> uniqueRecipients = new LinkedHashMap<>();
        for (UserDirectoryClient.Recipient recipient : recipients) {
            if (recipient != null && recipient.id() != null) uniqueRecipients.putIfAbsent(recipient.id(), recipient);
        }
        for (UserDirectoryClient.Recipient recipient : uniqueRecipients.values()) {
            notifications.save(NotificationEntity.builder().id(UUID.randomUUID()).userId(recipient.id()).type(type)
                    .title(request.getTitle()).body(request.getBody()).data(Map.of("broadcastId", broadcastId.toString()))
                    .isRead(false).createdAt(now).sourceEventId(broadcastId).build());
        }

        // Flush and count the rows actually persisted, rather than the raw User Service response.
        notifications.flush();
        long sentCount = notifications.countBySourceEventId(broadcastId);
        broadcasts.save(BroadcastEntity.builder().id(broadcastId).senderId(senderId).title(request.getTitle()).message(request.getBody())
                .targetGroup(type.equals("SYSTEM") ? "SYSTEM" : target).sentCount(Math.toIntExact(sentCount))
                .status("SENT").sentAt(now).createdAt(now).build());
    }

    private static BroadcastPageResponse.BroadcastHistoryDTO history(String type, String title, Instant sentAt,
                                                                      DateTimeFormatter formatter, long reach, long read, String body) {
        double openRate = reach == 0 ? 0.0 : read * 100.0 / reach;
        return BroadcastPageResponse.BroadcastHistoryDTO.builder().type(type).title(title)
                .sentAt(sentAt == null ? "N/A" : formatter.format(sentAt.atZone(ZoneId.systemDefault())))
                .viewRate(String.format(Locale.ROOT, "%.1f%%", openRate)).reach(reach).clicks(0).bounce("0.0%").body(body).build();
    }

    private static String normalizeTarget(String target) {
        String value = fold(target);
        if (value.contains("organizer") || value.contains("to chuc")) return "ORGANIZER";
        if (value.contains("attendee") || value.contains("tham gia") || value.contains("nguoi dung moi")) return "ATTENDEE";
        return "all";
    }

    private static String fold(String value) {
        return java.text.Normalizer.normalize(value == null ? "" : value, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").trim().toLowerCase(Locale.ROOT);
    }

    private static <T> List<T> safe(List<T> value) { return value == null ? List.of() : value; }

    private record HistoryItem(BroadcastPageResponse.BroadcastHistoryDTO value, long read, Instant sentAt) {
        long reach() { return value.getReach(); }
    }
}
