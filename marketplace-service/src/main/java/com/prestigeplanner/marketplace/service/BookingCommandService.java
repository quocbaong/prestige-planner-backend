package com.prestigeplanner.marketplace.service;

import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.Instant;

@Service
public class BookingCommandService {
    private final ServiceBookingRepository bookings;
    public BookingCommandService(ServiceBookingRepository bookings) { this.bookings = bookings; }

    @Transactional
    public ServiceBooking updateStatus(String id, String next, Jwt jwt) {
        ServiceBooking booking = bookings.findForUpdate(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        String userId = jwt.getClaimAsString("userId");
        String role = jwt.getClaimAsString("role");
        boolean vendor = "VENDOR".equals(role) && userId.equals(booking.getVendorId());
        boolean organizer = "ORGANIZER".equals(role) && userId.equals(booking.getOrganizerId());
        if ("ACCEPTED".equals(next) || "CONFIRMED".equals(next)) {
            if (!vendor) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            if (!"REQUESTED".equals(booking.getStatus())) throw new ResponseStatusException(HttpStatus.CONFLICT, "Invalid booking transition");
            next = "ACCEPTED";
        } else if ("IN_PROGRESS".equals(next)) {
            if (!vendor) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            if (!"ACCEPTED".equals(booking.getStatus()) && !"CONFIRMED".equals(booking.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Invalid booking transition");
            }
        } else if ("COMPLETED".equals(next)) {
            if (!vendor) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            if (!"IN_PROGRESS".equals(booking.getStatus()) && !"ACCEPTED".equals(booking.getStatus()) && !"CONFIRMED".equals(booking.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Invalid booking transition");
            }
        } else if ("CANCELLED".equals(next)) {
            if (!vendor && !organizer) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            if ("CANCELLED".equals(booking.getStatus())) return booking;
            booking.setCancelledAt(Instant.now());
        } else {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Use the admin deposit verification endpoint to confirm");
        }
        booking.setStatus(next);
        return bookings.save(booking);
    }

    @Transactional
    public ServiceBooking verifyDeposit(String id, Jwt jwt) {
        String role = jwt.getClaimAsString("role");
        if (!"ADMIN".equals(role) && !"ROLE_ADMIN".equals(role)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        ServiceBooking booking = bookings.findForUpdate(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if ("CANCELLED".equals(booking.getStatus())) throw new ResponseStatusException(HttpStatus.CONFLICT, "Booking is cancelled");
        if (booking.getDepositVerifiedAt() == null) {
            booking.setDepositVerifiedAt(LocalDateTime.now(ZoneOffset.UTC));
            booking.setDepositVerifiedBy(jwt.getClaimAsString("userId"));
        }
        booking.setStatus("CONFIRMED");
        return bookings.save(booking);
    }
}
