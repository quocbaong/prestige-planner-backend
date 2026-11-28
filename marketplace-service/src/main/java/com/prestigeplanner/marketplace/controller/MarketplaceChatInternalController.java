package com.prestigeplanner.marketplace.controller;

import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.entity.ServicePackage;
import com.prestigeplanner.marketplace.entity.ServiceProposal;
import com.prestigeplanner.marketplace.entity.ServiceRequest;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import com.prestigeplanner.marketplace.repository.ServicePackageRepository;
import com.prestigeplanner.marketplace.repository.ServiceProposalRepository;
import com.prestigeplanner.marketplace.repository.ServiceRequestRepository;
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
    private final ServiceRequestRepository requests;
    private final ServiceProposalRepository proposals;
    private final String serviceToken;

    public MarketplaceChatInternalController(ServicePackageRepository services, ServiceBookingRepository bookings,
          ServiceRequestRepository requests, ServiceProposalRepository proposals,
          @Value("${CHAT_MARKETPLACE_INTERNAL_TOKEN:}") String serviceToken) {
        this.services = services;
        this.bookings = bookings;
        this.requests = requests;
        this.proposals = proposals;
        this.serviceToken = serviceToken;
    }

    @GetMapping("/context-verify")
    public Map<String, Object> verify(@RequestHeader(value="X-Service-Token", required=false) String token,
          @RequestParam String contextType, @RequestParam String contextId,
          @RequestParam String requesterId, @RequestParam String requesterRole,
          @RequestParam(required = false) String counterpartId) {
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
        } else if ("RFP".equals(contextType)) {
            // A service request (RFP) chat between its organizer and one vendor. A vendor may open it
            // while the request is OPEN, or later if they proposed on it; the organizer opens it from a
            // proposal, so counterpartId must be a vendor who proposed on this request.
            ServiceRequest request = requests.findById(contextId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            String organizerId = request.getOrganizerId();
            if (organizerId == null || organizerId.isBlank()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            ServiceProposal proposal;
            if ("VENDOR".equals(requesterRole) && !requesterId.equals(organizerId)) {
                proposal = proposalBy(contextId, requesterId);
                if (proposal == null && !"OPEN".equals(request.getStatus())) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
                result.put("vendorId", requesterId);
            } else if ("ORGANIZER".equals(requesterRole) && requesterId.equals(organizerId) && counterpartId != null) {
                proposal = proposalBy(contextId, counterpartId);
                if (proposal == null) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
                result.put("vendorId", counterpartId);
            } else throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            result.put("organizerId", organizerId);
            result.put("organizerName", request.getOrganizerName());
            if (proposal != null) result.put("vendorName", proposal.getVendorName());
            result.put("title", request.getTitle());
            result.put("eventId", request.getEventId());
            result.put("contactUnlocked", false);
        } else throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return result;
    }

    private ServiceProposal proposalBy(String requestId, String vendorId) {
        return proposals.findByRequestIdOrderByCreatedAtDesc(requestId).stream()
                .filter(p -> vendorId.equals(p.getVendorId())).findFirst().orElse(null);
    }
}
