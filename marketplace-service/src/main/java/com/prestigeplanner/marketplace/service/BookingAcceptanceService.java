package com.prestigeplanner.marketplace.service;

import com.prestigeplanner.marketplace.client.EventDirectoryClient;
import com.prestigeplanner.marketplace.client.NotificationClient;
import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.sql.Timestamp;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Service
public class BookingAcceptanceService {
    private static final Logger log = LoggerFactory.getLogger(BookingAcceptanceService.class);
    private static final String EXPIRY = "Hết hạn: chưa đặt cọc trước khi sự kiện bắt đầu";
    private final ServiceBookingRepository bookings;
    private final EventDirectoryClient events;
    private final MarketplaceSettingsService settings;
    private final NotificationClient notifications;
    private final JdbcTemplate jdbc;
    private final BookingLinkCancellationService linkCancellations;
    public BookingAcceptanceService(ServiceBookingRepository bookings, EventDirectoryClient events, MarketplaceSettingsService settings, NotificationClient notifications, JdbcTemplate jdbc, BookingLinkCancellationService linkCancellations) {
        this.bookings = bookings; this.events = events; this.settings = settings; this.notifications = notifications; this.jdbc = jdbc; this.linkCancellations = linkCancellations;
    }
    @Scheduled(fixedDelayString = "${prestigeplanner.marketplace.booking-completion-delay-ms:60000}")
    @Transactional
    public void completeAndExpire() {
        Instant now = Instant.now();
        for (ServiceBooking b : bookings.completionCandidates(now)) {
            EventDirectoryClient.EventDetails event = event(b);
            if (event == null || !"COMPLETED".equals(event.status()) || event.endDate() == null || !event.endDate().isBefore(now)) continue;
            Instant deadline = now.plus(settings.windowHours(), ChronoUnit.HOURS);
            if (bookings.complete(b.getId(), now, deadline) == 1) notify(b, "booking.completed", deadline, null);
        }
        for (ServiceBooking b : bookings.expiryCandidates(now)) {
            Instant start = b.getEventStartAt();
            if (start == null) { var event = event(b); if (event == null) continue; start = event.startDate(); }
            if (start != null && !start.isAfter(now)) linkCancellations.reserveDepositId(b);
            if (start != null && !start.isAfter(now) && bookings.expire(b.getId(), now, EXPIRY) == 1) {
                linkCancellations.afterCommit(b);
                notify(b, "booking.expired", null, EXPIRY);
            }
        }
    }
    private EventDirectoryClient.EventDetails event(ServiceBooking b) {
        if (b.getEventId() == null || b.getEventId().isBlank()) return null;
        try { var event = events.getEvent(b.getEventId()); return event != null && b.getEventId().equals(event.eventId()) ? event : null; }
        catch (ResponseStatusException ex) { log.warn("Không thể xác minh sự kiện {}: {}", b.getEventId(), ex.getReason()); return null; }
    }
    @Scheduled(fixedDelayString = "${prestigeplanner.marketplace.booking-auto-accept-delay-ms:60000}")
    @Transactional
    public void autoAccept() {
        Instant now = Instant.now();
        jdbc.query("update service_bookings set status='WORK_ACCEPTED', work_accepted_at=?, auto_accepted=true where status='COMPLETED' and acceptance_deadline < ? returning id, service_name, event_id, event_name, organizer_id, vendor_id", rs -> {
            ServiceBooking b = new ServiceBooking(); b.setId(rs.getString("id")); b.setServiceName(rs.getString("service_name")); b.setEventId(rs.getString("event_id")); b.setEventName(rs.getString("event_name")); b.setOrganizerId(rs.getString("organizer_id")); b.setVendorId(rs.getString("vendor_id"));
            notify(b, "booking.auto-accepted", null, null);
        }, Timestamp.from(now), Timestamp.from(now));
    }
    @Transactional
    public ServiceBooking respond(String id, String reason, boolean dispute, Jwt jwt) {
        if (dispute && (reason == null || reason.isBlank())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Vui lòng nhập lý do khiếu nại");
        ServiceBooking b = bookings.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        String actor = jwt.getClaimAsString("userId");
        if (!"ORGANIZER".equals(jwt.getClaimAsString("role")) || actor == null || !actor.equals(b.getOrganizerId())) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        Instant now = Instant.now();
        if (bookings.respond(id, actor, now, dispute ? "DISPUTED" : "WORK_ACCEPTED", dispute ? null : now, dispute ? reason : null, dispute ? now : null) != 1) throw new ResponseStatusException(HttpStatus.CONFLICT, "Đơn dịch vụ không còn trong thời hạn nghiệm thu");
        notify(b, dispute ? "booking.disputed" : "booking.work-accepted", null, dispute ? reason : null);
        return bookings.findById(id).orElseThrow();
    }
    @Transactional(readOnly = true)
    public java.util.List<ServiceBooking> disputes(String status) {
        if ("DISPUTED".equals(status)) return bookings.findByStatusOrderByCreatedAtDesc(status);
        if ("RESOLVED".equals(status)) return bookings.findByDisputeResolvedAtIsNotNullOrderByCreatedAtDesc();
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Trạng thái khiếu nại không hợp lệ");
    }

    @Transactional
    public ServiceBooking resolve(String id, String outcome, String note, String actor) {
        if ((!"PAY_VENDOR".equals(outcome) && !"REFUND_ORGANIZER".equals(outcome)) || note == null || note.isBlank())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Vui lòng chọn kết quả và nhập ghi chú");
        ServiceBooking b = bookings.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        Instant now = Instant.now();
        boolean pay = "PAY_VENDOR".equals(outcome);
        if (bookings.resolveDispute(id, pay ? "WORK_ACCEPTED" : "REFUNDED", pay ? now : null, outcome, note.trim(), actor, now) != 1)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Khiếu nại không còn chờ xử lý");
        Map<String,Object> payload = new HashMap<>();
        payload.put("bookingId", b.getId()); payload.put("serviceName", b.getServiceName()); payload.put("eventId", b.getEventId()); payload.put("eventName", b.getEventName()); payload.put("organizerId", b.getOrganizerId()); payload.put("vendorId", b.getVendorId());
        payload.put("outcome", outcome); payload.put("note", note.trim());
        notifications.sendEvent(eventId("booking.dispute-resolved", id), "booking.dispute-resolved", payload);
        return bookings.findById(id).orElseThrow();
    }
    private static String eventId(String type, String bookingId) {
        return UUID.nameUUIDFromBytes((type + ":" + bookingId).getBytes(StandardCharsets.UTF_8)).toString();
    }
    private void notify(ServiceBooking b, String type, Instant deadline, String reason) {
        Map<String,Object> payload = new HashMap<>();
        payload.put("bookingId", b.getId()); payload.put("serviceName", b.getServiceName()); payload.put("eventId", b.getEventId()); payload.put("eventName", b.getEventName()); payload.put("organizerId", b.getOrganizerId()); payload.put("vendorId", b.getVendorId());
        if (deadline != null) payload.put("acceptanceDeadline", deadline.toString());
        if (reason != null) payload.put("reason", reason);
        notifications.sendEvent(eventId(type, b.getId()), type, payload);
    }
}
