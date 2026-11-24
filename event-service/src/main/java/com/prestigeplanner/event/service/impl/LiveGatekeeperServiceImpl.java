package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.client.TicketAccessPort;
import com.prestigeplanner.event.dto.response.JoinMeetingResponse;
import com.prestigeplanner.event.dto.response.LiveAccessStatus;
import com.prestigeplanner.event.dto.response.LiveEventAccessResponse;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.entity.EventOnlineConfig;
import com.prestigeplanner.event.entity.EventOnlineSession;
import com.prestigeplanner.event.repository.EventOnlineConfigRepository;
import com.prestigeplanner.event.repository.EventOnlineSessionRepository;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.service.LiveGatekeeperService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class LiveGatekeeperServiceImpl implements LiveGatekeeperService {
    private final EventRepository events;
    private final EventOnlineConfigRepository onlineConfigs;
    private final EventOnlineSessionRepository sessions;
    private final TicketAccessPort ticketClient;

    @Override
    @Transactional
    public LiveEventAccessResponse checkAccess(UUID eventId, String userEmail, String sessionId, boolean forceKick) {
        if (userEmail == null || userEmail.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Không tìm thấy thông tin email người dùng");
        }

        Event event = events.findById(eventId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy sự kiện"));

        EventOnlineConfig onlineConfig = onlineConfigs.findByEventId(eventId).orElse(null);
        if (!isOnline(event, onlineConfig)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Sự kiện này không phải sự kiện trực tuyến");
        }

        // 1 & 2. Kiểm tra sở hữu vé & trạng thái vé
        var ticket = ticketClient.checkAccess(eventId, userEmail);
        if (!ticket.hasTicket()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bạn không sở hữu vé tham dự sự kiện này");
        }
        if (!"ACTIVE".equalsIgnoreCase(ticket.status()) && !"USED".equalsIgnoreCase(ticket.status())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Vé của bạn không ở trạng thái hợp lệ để tham gia sự kiện");
        }

        int opensMinutes = (onlineConfig != null && onlineConfig.getOpensMinutesBefore() != null)
                ? onlineConfig.getOpensMinutesBefore() : 30;
        String platform = (onlineConfig != null && onlineConfig.getPlatform() != null)
                ? onlineConfig.getPlatform() : "ZOOM";

        Instant now = Instant.now();
        Instant startDate = event.getStartDate();
        Instant opensAt = startDate != null ? startDate.minus(opensMinutes, ChronoUnit.MINUTES) : now;
        Instant endDate = event.getEndDate() != null ? event.getEndDate() : (startDate != null ? startDate.plus(24, ChronoUnit.HOURS) : now.plus(24, ChronoUnit.HOURS));

        // 3. Khung giờ
        if (now.isBefore(opensAt)) {
            return LiveEventAccessResponse.builder()
                    .status(LiveAccessStatus.COUNTDOWN)
                    .eventId(eventId)
                    .eventTitle(event.getTitle())
                    .platform(platform)
                    .startDate(startDate)
                    .opensAt(opensAt)
                    .opensMinutesBefore(opensMinutes)
                    .ticketCode(ticket.ticketCode())
                    .checkedIn(ticket.checkedInAt() != null)
                    .message("Cổng phòng họp sẽ mở trước giờ bắt đầu " + opensMinutes + " phút.")
                    .build();
        }

        if (now.isAfter(endDate)) {
            return LiveEventAccessResponse.builder()
                    .status(LiveAccessStatus.ENDED)
                    .eventId(eventId)
                    .eventTitle(event.getTitle())
                    .platform(platform)
                    .startDate(startDate)
                    .opensAt(opensAt)
                    .opensMinutesBefore(opensMinutes)
                    .ticketCode(ticket.ticketCode())
                    .checkedIn(ticket.checkedInAt() != null)
                    .message("Sự kiện trực tuyến đã kết thúc.")
                    .build();
        }

        // 4. Session đơn nhất (Single Session / Concurrency Check)
        String currentSessionId = (sessionId != null && !sessionId.isBlank()) ? sessionId : UUID.randomUUID().toString();
        var existingSessionOpt = sessions.findByEventIdAndUserEmailIgnoreCase(eventId, userEmail);

        if (existingSessionOpt.isPresent()) {
            var existing = existingSessionOpt.get();
            boolean isSameSession = existing.getSessionId().equals(currentSessionId);
            boolean isHeartbeatActive = existing.getLastHeartbeat().isAfter(now.minusSeconds(60));

            if (!isSameSession && isHeartbeatActive && !forceKick) {
                return LiveEventAccessResponse.builder()
                        .status(LiveAccessStatus.SESSION_CONFLICT)
                        .eventId(eventId)
                        .eventTitle(event.getTitle())
                        .platform(platform)
                        .startDate(startDate)
                        .opensAt(opensAt)
                        .opensMinutesBefore(opensMinutes)
                        .ticketCode(ticket.ticketCode())
                        .checkedIn(ticket.checkedInAt() != null)
                        .activeSessionId(existing.getSessionId())
                        .message("Tài khoản của bạn đang truy cập phòng họp trên thiết bị khác.")
                        .build();
            }

            // Take over or renew session
            existing.setSessionId(currentSessionId);
            existing.setLastHeartbeat(now);
            sessions.save(existing);
        } else {
            sessions.save(EventOnlineSession.builder()
                    .id(UUID.randomUUID())
                    .eventId(eventId)
                    .userEmail(userEmail.toLowerCase(Locale.ROOT))
                    .sessionId(currentSessionId)
                    .lastHeartbeat(now)
                    .createdAt(now)
                    .build());
        }

        return LiveEventAccessResponse.builder()
                .status(LiveAccessStatus.READY)
                .eventId(eventId)
                .eventTitle(event.getTitle())
                .platform(platform)
                .startDate(startDate)
                .opensAt(opensAt)
                .opensMinutesBefore(opensMinutes)
                .ticketCode(ticket.ticketCode())
                .checkedIn(ticket.checkedInAt() != null)
                .activeSessionId(currentSessionId)
                .message("Phòng họp đã sẵn sàng. Bạn có thể tham gia ngay bây giờ.")
                .build();
    }

    @Override
    @Transactional
    public JoinMeetingResponse joinMeeting(UUID eventId, String userEmail, String sessionId, String deviceInfo, String ipAddress, boolean forceKick) {
        if (userEmail == null || userEmail.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Không tìm thấy thông tin email người dùng");
        }

        Event event = events.findById(eventId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy sự kiện"));

        EventOnlineConfig onlineConfig = onlineConfigs.findByEventId(eventId).orElse(null);
        if (!isOnline(event, onlineConfig)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Sự kiện này không phải sự kiện trực tuyến");
        }

        // 1 & 2. Kiểm tra sở hữu vé & trạng thái vé
        var ticket = ticketClient.checkAccess(eventId, userEmail);
        if (!ticket.hasTicket()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bạn không sở hữu vé tham dự sự kiện này");
        }
        if (!"ACTIVE".equalsIgnoreCase(ticket.status()) && !"USED".equalsIgnoreCase(ticket.status())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Vé của bạn không ở trạng thái hợp lệ để tham gia sự kiện");
        }

        int opensMinutes = (onlineConfig != null && onlineConfig.getOpensMinutesBefore() != null)
                ? onlineConfig.getOpensMinutesBefore() : 30;
        String platform = (onlineConfig != null && onlineConfig.getPlatform() != null)
                ? onlineConfig.getPlatform() : "ZOOM";

        Instant now = Instant.now();
        Instant startDate = event.getStartDate();
        Instant opensAt = startDate != null ? startDate.minus(opensMinutes, ChronoUnit.MINUTES) : now;
        Instant endDate = event.getEndDate() != null ? event.getEndDate() : (startDate != null ? startDate.plus(24, ChronoUnit.HOURS) : now.plus(24, ChronoUnit.HOURS));

        // 3. Khung giờ
        if (now.isBefore(opensAt)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Chưa đến giờ mở cổng phòng họp");
        }
        if (now.isAfter(endDate)) {
            throw new ResponseStatusException(HttpStatus.GONE, "Sự kiện trực tuyến đã kết thúc");
        }

        // 4. Session
        String currentSessionId = (sessionId != null && !sessionId.isBlank()) ? sessionId : UUID.randomUUID().toString();
        var existingSessionOpt = sessions.findByEventIdAndUserEmailIgnoreCase(eventId, userEmail);
        if (existingSessionOpt.isPresent()) {
            var existing = existingSessionOpt.get();
            boolean isSameSession = existing.getSessionId().equals(currentSessionId);
            boolean isHeartbeatActive = existing.getLastHeartbeat().isAfter(now.minusSeconds(60));
            if (!isSameSession && isHeartbeatActive && !forceKick) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Tài khoản của bạn đang phát video trên thiết bị khác");
            }
            existing.setSessionId(currentSessionId);
            existing.setLastHeartbeat(now);
            if (deviceInfo != null) existing.setDeviceInfo(deviceInfo);
            if (ipAddress != null) existing.setIpAddress(ipAddress);
            sessions.save(existing);
        } else {
            sessions.save(EventOnlineSession.builder()
                    .id(UUID.randomUUID())
                    .eventId(eventId)
                    .userEmail(userEmail.toLowerCase(Locale.ROOT))
                    .sessionId(currentSessionId)
                    .deviceInfo(deviceInfo)
                    .ipAddress(ipAddress)
                    .lastHeartbeat(now)
                    .createdAt(now)
                    .build());
        }

        // Điểm danh vé trực tuyến (checkedInAt = Instant.now()) qua ticket-service
        var checkedTicket = ticketClient.onlineCheckIn(eventId, userEmail);
        Instant checkedInAt = checkedTicket.checkedInAt() != null ? checkedTicket.checkedInAt() : now;

        // Sinh One-Time Meeting Token (hết hạn sau 60s)
        String meetingToken = "OTM-" + UUID.randomUUID().toString().replace("-", "");

        return JoinMeetingResponse.builder()
                .meetingToken(meetingToken)
                .eventId(eventId)
                .eventTitle(event.getTitle())
                .platform(platform)
                .meetingUrl(onlineConfig != null ? onlineConfig.getMeetingUrl() : null)
                .meetingId(onlineConfig != null ? onlineConfig.getMeetingId() : null)
                .passcode(onlineConfig != null ? onlineConfig.getPasscode() : null)
                .accessInstructions(onlineConfig != null ? onlineConfig.getAccessInstructions() : null)
                .opensMinutesBefore(opensMinutes)
                .checkedInAt(checkedInAt)
                .expiresInSeconds(60)
                .sessionId(currentSessionId)
                .message("Xác thực cổng thành công. Vui lòng tham gia phòng họp an toàn.")
                .build();
    }

    @Override
    @Transactional
    public boolean heartbeat(UUID eventId, String userEmail, String sessionId) {
        if (userEmail == null || sessionId == null || sessionId.isBlank()) return false;
        var existing = sessions.findByEventIdAndUserEmailIgnoreCase(eventId, userEmail);
        if (existing.isPresent() && sessionId.equals(existing.get().getSessionId())) {
            existing.get().setLastHeartbeat(Instant.now());
            sessions.save(existing.get());
            return true;
        }
        return false;
    }

    private boolean isOnline(Event event, EventOnlineConfig config) {
        if (config != null) return true;
        if (event == null) return false;
        String venue = event.getVenue() == null ? "" : event.getVenue().toLowerCase(Locale.ROOT);
        String address = event.getAddress() == null ? "" : event.getAddress().toLowerCase(Locale.ROOT);
        return venue.contains("trực tuyến") || venue.contains("online")
                || address.contains("trực tuyến") || address.contains("online");
    }
}
