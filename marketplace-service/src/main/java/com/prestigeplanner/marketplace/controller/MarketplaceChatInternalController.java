package com.prestigeplanner.marketplace.controller;

import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.entity.ServicePackage;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import com.prestigeplanner.marketplace.repository.ServicePackageRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/internal/marketplace")
public class MarketplaceChatInternalController {
    private final ServicePackageRepository services;
    private final ServiceBookingRepository bookings;
    private final String serviceToken;

    public MarketplaceChatInternalController(ServicePackageRepository services, ServiceBookingRepository bookings,
          @Value("${CHAT_MARKETPLACE_INTERNAL_TOKEN:}") String serviceToken) {
        this.services = services;
        this.bookings = bookings;
        this.serviceToken = serviceToken;
    }

    @GetMapping("/context-verify")
    public Map<String, Object> verify(@RequestHeader(value="X-Service-Token", required=false) String token,
          @RequestParam String contextType, @RequestParam String contextId,
          @RequestParam String requesterId, @RequestParam String requesterRole) {
        if (serviceToken.isBlank() || token == null || !MessageDigest.isEqual(serviceToken.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        if ("SERVICE".equals(contextType)) {
            ServicePackage service = services.findById(contextId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            if (!"ORGANIZER".equals(requesterRole) || !"ACTIVE".equals(service.getStatus()) ||
                    service.getVendorId() == null || service.getVendorId().isBlank() || requesterId.equals(service.getVendorId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            }
            result.put("organizerId", requesterId);
            result.put("vendorId", service.getVendorId());
            result.put("vendorName", service.getVendorName());
            result.put("title", service.getName());
            result.put("contactUnlocked", false);
        } else if ("BOOKING".equals(contextType)) {
            ServiceBooking booking = bookings.findById(contextId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            if ((!requesterId.equals(booking.getOrganizerId()) && !requesterId.equals(booking.getVendorId())) ||
                    booking.getOrganizerId() == null || booking.getVendorId() == null) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            result.put("organizerId", booking.getOrganizerId());
            result.put("organizerName", booking.getOrganizerName());
            result.put("vendorId", booking.getVendorId());
            result.put("vendorName", booking.getVendorName());
            result.put("title", booking.getServiceName());
            result.put("eventId", booking.getEventId());
            result.put("bookingStatus", booking.getStatus());
            result.put("cancelledAt", booking.getCancelledAt());
            result.put("contactUnlocked", "CONFIRMED".equals(booking.getStatus()) && booking.getDepositVerifiedAt() != null);
        } else throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return result;
    }
}
