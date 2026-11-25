package com.prestigeplanner.marketplace.service;

import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.client.EventDirectoryClient;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;

@Service
public class BookingCommandService {
    private final ServiceBookingRepository bookings;
    private final EventDirectoryClient events;
    private final BookingLinkCancellationService linkCancellations;
    public BookingCommandService(ServiceBookingRepository bookings, EventDirectoryClient events, BookingLinkCancellationService linkCancellations) {
        this.bookings = bookings;
        this.events = events;
        this.linkCancellations = linkCancellations;
    }

    @Transactional
    public ServiceBooking updateStatus(String id, String next, Jwt jwt) {
        ServiceBooking booking = bookings.findForUpdate(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        String userId = jwt.getClaimAsString("userId");
        String role = jwt.getClaimAsString("role");
        boolean vendor = "VENDOR".equals(role) && userId != null && userId.equals(booking.getVendorId());
        boolean organizer = "ORGANIZER".equals(role) && userId != null && userId.equals(booking.getOrganizerId());
        if ("ACCEPTED".equals(next) || "CONFIRMED".equals(next)) {
            if (!vendor) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            if (!"REQUESTED".equals(booking.getStatus())) throw new ResponseStatusException(HttpStatus.CONFLICT, "Trạng thái đơn dịch vụ không hợp lệ");
            next = "ACCEPTED";
        } else if ("IN_PROGRESS".equals(next)) {
            if (!vendor) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            if (!"CONFIRMED".equals(booking.getStatus()) || booking.getDepositPaidAt() == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Đơn dịch vụ chưa thanh toán cọc");
            }
        } else if ("COMPLETED".equals(next)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Đơn dịch vụ được hoàn thành tự động khi sự kiện kết thúc");
        } else if ("CANCELLED".equals(next)) {
            if (!vendor && !organizer) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            if ("CANCELLED".equals(booking.getStatus())) return booking;
            if (!java.util.Set.of("REQUESTED", "ACCEPTED", "CONFIRMED", "IN_PROGRESS").contains(booking.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Không thể hủy đơn dịch vụ ở trạng thái này");
            }
            EventDirectoryClient.EventDetails event;
            try {
                if (booking.getEventId() == null || booking.getEventId().isBlank()) {
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
                }
                event = events.getEvent(booking.getEventId());
                if (event == null || !booking.getEventId().equals(event.eventId()) || event.startDate() == null) {
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
                }
            } catch (ResponseStatusException ex) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "Không thể xác minh thời gian bắt đầu sự kiện, vui lòng thử lại sau", ex);
            }
            Instant now = Instant.now();
            if (!"REQUESTED".equals(booking.getStatus()) && !event.startDate().isAfter(now)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Sự kiện đã bắt đầu, không thể hủy; vui lòng dùng khiếu nại");
            }
            linkCancellations.reserveDepositId(booking);
            if (booking.getCancelledAt() == null) booking.setCancelledAt(now);
            booking.setCancelledBy(organizer ? "ORGANIZER" : "VENDOR");
        } else {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Không thể thay đổi trạng thái đơn dịch vụ");
        }
        booking.setStatus(next);
        ServiceBooking saved = bookings.save(booking);
        if ("CANCELLED".equals(next)) linkCancellations.afterCommit(saved);
        return saved;
    }

}
