package com.prestigeplanner.marketplace.controller;

import com.prestigeplanner.marketplace.dto.request.*;
import com.prestigeplanner.marketplace.dto.response.MarketplaceStatsResponse;
import com.prestigeplanner.marketplace.dto.response.BookingPaymentResponse;
import com.prestigeplanner.marketplace.client.PaymentClient.PaymentServiceException;
import com.prestigeplanner.marketplace.entity.*;
import com.prestigeplanner.marketplace.service.MarketplaceService;
import com.prestigeplanner.marketplace.service.BookingCommandService;
import com.prestigeplanner.marketplace.service.BookingPaymentService;
import com.prestigeplanner.marketplace.security.TrustedIdentity;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/v1/marketplace")
@RequiredArgsConstructor
public class MarketplaceController {

    private final MarketplaceService marketplaceService;
    private final TrustedIdentity identity;
    private final BookingCommandService bookingCommands;
    private final BookingPaymentService bookingPayments;
    private final com.prestigeplanner.marketplace.service.MarketplaceSettingsService settings;
    private final com.prestigeplanner.marketplace.service.BookingAcceptanceService acceptance;

    private Jwt requireAdmin(HttpServletRequest request) {
        Jwt jwt = identity.require(request);
        String role = jwt.getClaimAsString("role");
        if (!"ADMIN".equals(role) && !"ROLE_ADMIN".equals(role)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return jwt;
    }

    private void requireServiceOwner(HttpServletRequest request, String serviceId) {
        Jwt jwt = identity.require(request);
        ServicePackage service = marketplaceService.getServiceById(serviceId);
        if (!"VENDOR".equals(jwt.getClaimAsString("role")) || !jwt.getClaimAsString("userId").equals(service.getVendorId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    // ==========================================
    // PUBLIC / ORGANIZER SERVICE MARKETPLACE
    // ==========================================

    @GetMapping("/services")
    public ResponseEntity<List<ServicePackage>> getServices(
            @RequestParam(required = false, defaultValue = "ACTIVE") String status,
            @RequestParam(required = false) String categoryId,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String vendorId,
            @RequestParam(required = false) Long minPrice,
            @RequestParam(required = false) Long maxPrice
    ) {
        List<ServicePackage> result = marketplaceService.getRankedServices(status, categoryId, search, vendorId, minPrice, maxPrice);
        return ResponseEntity.ok(result);
    }

    @GetMapping("/services/{id}")
    public ResponseEntity<ServicePackage> getServiceById(@PathVariable String id) {
        return ResponseEntity.ok(marketplaceService.getServiceById(id));
    }

    // ==========================================
    // ADMIN ENDPOINTS (APPROVAL / REVIEWS / STATS)
    // ==========================================

    @GetMapping("/admin/disputes")
    public List<ServiceBooking> disputes(HttpServletRequest request, @RequestParam(defaultValue = "DISPUTED") String status) {
        requireAdmin(request);
        return acceptance.disputes(status);
    }
    @PostMapping("/admin/disputes/{bookingId}/resolve")
    public ServiceBooking resolveDispute(@PathVariable String bookingId, @RequestBody(required = false) Map<String, String> body, HttpServletRequest request) {
        Jwt admin = requireAdmin(request);
        return acceptance.resolve(bookingId, body == null ? null : body.get("outcome"), body == null ? null : body.get("note"), admin.getClaimAsString("userId"));
    }

    @GetMapping("/admin/settings")
    public Map<String, String> settings(HttpServletRequest request) { requireAdmin(request); return settings.get(); }
    @PutMapping("/admin/settings")
    public Map<String, String> updateSettings(HttpServletRequest request, @RequestBody Map<String, String> values) {
        return settings.put(values, requireAdmin(request).getClaimAsString("userId"));
    }
    @PostMapping("/bookings/{id}/accept-work")
    public ServiceBooking acceptWork(@PathVariable String id, HttpServletRequest request) { return acceptance.respond(id, null, false, identity.require(request)); }
    @PostMapping("/bookings/{id}/dispute")
    public ServiceBooking dispute(@PathVariable String id, @RequestBody(required = false) Map<String, String> body, HttpServletRequest request) {
        return acceptance.respond(id, body == null ? null : body.get("reason"), true, identity.require(request));
    }

    @GetMapping("/admin/services")
    public ResponseEntity<List<ServicePackage>> getAdminServices(
            HttpServletRequest httpRequest,
            @RequestParam(required = false, defaultValue = "ALL") String status,
            @RequestParam(required = false) String categoryId,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String vendorId
    ) {
        requireAdmin(httpRequest);
        List<ServicePackage> result = marketplaceService.getServices(status, categoryId, search, vendorId, null, null);
        return ResponseEntity.ok(result);
    }

    @GetMapping("/admin/stats")
    public ResponseEntity<MarketplaceStatsResponse> getAdminStats(HttpServletRequest httpRequest) {
        requireAdmin(httpRequest);
        return ResponseEntity.ok(marketplaceService.getStats());
    }

    @PostMapping("/admin/services/{id}/approve")
    public ResponseEntity<ServicePackage> approveService(
            @PathVariable String id,
            HttpServletRequest httpRequest,
            @RequestBody(required = false) AdminReviewRequest request
    ) {
        requireAdmin(httpRequest);
        String note = request != null ? request.getAdminNote() : null;
        return ResponseEntity.ok(marketplaceService.approveService(id, note));
    }

    @PostMapping("/admin/services/{id}/reject")
    public ResponseEntity<ServicePackage> rejectService(
            @PathVariable String id,
            HttpServletRequest httpRequest,
            @RequestBody(required = false) AdminReviewRequest request
    ) {
        requireAdmin(httpRequest);
        String reason = request != null ? request.getReason() : null;
        return ResponseEntity.ok(marketplaceService.rejectService(id, reason));
    }

    @PostMapping("/admin/services/{id}/revision")
    public ResponseEntity<ServicePackage> requestRevision(
            @PathVariable String id,
            HttpServletRequest httpRequest,
            @RequestBody(required = false) AdminReviewRequest request
    ) {
        requireAdmin(httpRequest);
        String reason = request != null ? request.getReason() : null;
        return ResponseEntity.ok(marketplaceService.requestRevision(id, reason));
    }

    @PostMapping("/admin/services/bulk-approve")
    public ResponseEntity<List<ServicePackage>> bulkApprove(
            HttpServletRequest httpRequest,
            @Valid @RequestBody BulkApproveRequest request
    ) {
        requireAdmin(httpRequest);
        return ResponseEntity.ok(marketplaceService.bulkApprove(request.getIds(), request.getAdminNote()));
    }

    @PatchMapping("/admin/services/{id}/toggle-status")
    public ResponseEntity<ServicePackage> adminToggleStatus(
            @PathVariable String id,
            HttpServletRequest httpRequest
    ) {
        requireAdmin(httpRequest);
        return ResponseEntity.ok(marketplaceService.toggleStatus(id));
    }

    private String decodeHeader(String value) {
        if (value == null) return null;
        try {
            return new String(value.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return value;
        }
    }

    // ==========================================
    // VENDOR SERVICE MANAGEMENT
    // ==========================================

    @GetMapping("/vendor/services")
    public ResponseEntity<List<ServicePackage>> getVendorServices(
            HttpServletRequest httpRequest,
            @RequestParam(required = false) String vendorId,
            @RequestParam(required = false) String status
    ) {
        Jwt jwt = identity.require(httpRequest);
        if (!"VENDOR".equals(jwt.getClaimAsString("role"))) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return ResponseEntity.ok(marketplaceService.getServices(status, null, null, jwt.getClaimAsString("userId"), null, null));
    }

    @PostMapping("/vendor/services")
    public ResponseEntity<ServicePackage> createService(
            HttpServletRequest httpRequest,
            @Valid @RequestBody CreateServiceRequest request
    ) {
        Jwt jwt = identity.require(httpRequest);
        if (!"VENDOR".equals(jwt.getClaimAsString("role"))) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        String userName = jwt.getClaimAsString("fullName");
        if (userName == null || userName.isBlank()) userName = "Vendor";
        ServicePackage created = marketplaceService.createService(request, jwt.getClaimAsString("userId"), userName, jwt.getSubject(), request.getVendorPhone());
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PutMapping("/vendor/services/{id}")
    public ResponseEntity<ServicePackage> updateService(
            @PathVariable String id,
            HttpServletRequest httpRequest,
            @RequestBody UpdateServiceRequest request
    ) {
        requireServiceOwner(httpRequest, id);
        return ResponseEntity.ok(marketplaceService.updateService(id, request));
    }

    @PatchMapping("/vendor/services/{id}/toggle-status")
    public ResponseEntity<ServicePackage> toggleStatus(@PathVariable String id, HttpServletRequest httpRequest) {
        requireServiceOwner(httpRequest, id);
        return ResponseEntity.ok(marketplaceService.toggleStatus(id));
    }

    @DeleteMapping("/vendor/services/{id}")
    public ResponseEntity<Void> deleteService(@PathVariable String id, HttpServletRequest httpRequest) {
        requireServiceOwner(httpRequest, id);
        marketplaceService.deleteService(id);
        return ResponseEntity.noContent().build();
    }

    // ==========================================
    // BOOKINGS / INQUIRIES (ORGANIZER & VENDOR)
    // ==========================================

    @PostMapping("/bookings")
    public ResponseEntity<ServiceBooking> createBooking(
            HttpServletRequest httpRequest,
            @Valid @RequestBody CreateBookingRequest request
    ) {
        Jwt jwt = identity.require(httpRequest);
        if (!"ORGANIZER".equals(jwt.getClaimAsString("role"))) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        String userId = jwt.getClaimAsString("userId");
        String userName = jwt.getClaimAsString("fullName");
        if (userName == null || userName.isBlank()) userName = "Organizer";
        ServiceBooking booking = marketplaceService.createBooking(request, userId, userName, jwt.getSubject(), request.getOrganizerPhone());
        return ResponseEntity.status(HttpStatus.CREATED).body(booking);
    }

    @GetMapping("/bookings")
    public ResponseEntity<List<ServiceBooking>> getBookings(
            HttpServletRequest httpRequest,
            @RequestParam(required = false) String organizerId,
            @RequestParam(required = false) String vendorId,
            @RequestParam(required = false) String eventId,
            @RequestParam(required = false) String status
    ) {
        Jwt jwt = identity.require(httpRequest);
        String role = jwt.getClaimAsString("role");
        String actor = jwt.getClaimAsString("userId");
        if ("ORGANIZER".equals(role)) return ResponseEntity.ok(marketplaceService.getBookings(actor, null, eventId, null));
        if ("VENDOR".equals(role)) return ResponseEntity.ok(marketplaceService.getBookings(null, actor, null, null));
        if ("ADMIN".equals(role) || "ROLE_ADMIN".equals(role)) return ResponseEntity.ok(marketplaceService.getBookings(organizerId, vendorId, eventId, status));
        throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    @PatchMapping("/bookings/{id}/status")
    public ResponseEntity<ServiceBooking> updateBookingStatus(
            @PathVariable String id,
            HttpServletRequest httpRequest,
            @Valid @RequestBody UpdateBookingStatusRequest request
    ) {
        return ResponseEntity.ok(bookingCommands.updateStatus(id, request.getStatus(), identity.require(httpRequest)));
    }

    @GetMapping("/bookings/{id}")
    public ResponseEntity<ServiceBooking> getBooking(@PathVariable String id, HttpServletRequest httpRequest) {
        return ResponseEntity.ok(bookingPayments.get(id, identity.require(httpRequest)));
    }

    @PostMapping("/bookings/{id}/deposit-payment")
    public ResponseEntity<BookingPaymentResponse> depositPayment(
            @PathVariable String id, HttpServletRequest httpRequest) {
        return ResponseEntity.ok(bookingPayments.deposit(id, identity.require(httpRequest)));
    }

    @PostMapping("/bookings/{id}/shortfall-payment")
    public ResponseEntity<BookingPaymentResponse> shortfallPayment(
            @PathVariable String id, HttpServletRequest httpRequest) {
        return ResponseEntity.ok(bookingPayments.shortfall(id, identity.require(httpRequest)));
    }

    @ExceptionHandler(PaymentServiceException.class)
    public ResponseEntity<Map<String, String>> paymentFailure(PaymentServiceException ex) {
        return ResponseEntity.status(ex.getStatusCode()).body(Map.of("message", ex.getReason()));
    }

    // ==========================================
    // REVIEWS (ORGANIZER & PUBLIC)
    // ==========================================

    @PostMapping("/reviews")
    public ResponseEntity<ServiceReview> createReview(
            HttpServletRequest httpRequest,
            @Valid @RequestBody CreateReviewRequest request
    ) {
        Jwt jwt = identity.require(httpRequest);
        String organizerId = jwt.getClaimAsString("userId");
        String organizerName = jwt.getClaimAsString("fullName");
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(marketplaceService.createReview(request, organizerId, organizerName));
    }

    @GetMapping("/services/{id}/reviews")
    public ResponseEntity<List<ServiceReview>> getServiceReviews(@PathVariable String id) {
        return ResponseEntity.ok(marketplaceService.getServiceReviews(id));
    }

    @GetMapping("/reviews")
    public ResponseEntity<List<ServiceReview>> getReviews(
            @RequestParam(required = false) String serviceId,
            @RequestParam(required = false) String vendorId
    ) {
        return ResponseEntity.ok(marketplaceService.getReviews(serviceId, vendorId));
    }

    // ==========================================
    // REVERSE MARKETPLACE (RFP SERVICE REQUESTS & PROPOSALS)
    // ==========================================

    @PostMapping("/requests")
    public ResponseEntity<ServiceRequest> createServiceRequest(
            HttpServletRequest httpRequest,
            @Valid @RequestBody CreateServicePostRequest request
    ) {
        Jwt jwt = identity.require(httpRequest);
        String role = jwt.getClaimAsString("role");
        if (!"ORGANIZER".equals(role) && !"ADMIN".equals(role)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        String organizerId = jwt.getClaimAsString("userId");
        String organizerName = jwt.getClaimAsString("fullName");
        if (organizerName == null || organizerName.isBlank()) organizerName = "Organizer";
        ServiceRequest created = marketplaceService.createServiceRequest(
                request, organizerId, organizerName, jwt.getSubject(), request.getOrganizerPhone()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping("/requests")
    public ResponseEntity<List<ServiceRequest>> getServiceRequests(
            @RequestParam(required = false) String organizerId,
            @RequestParam(required = false) String categoryId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String search
    ) {
        return ResponseEntity.ok(marketplaceService.getServiceRequests(organizerId, categoryId, status, search));
    }

    @GetMapping("/requests/{id}")
    public ResponseEntity<ServiceRequest> getServiceRequestById(@PathVariable String id) {
        return ResponseEntity.ok(marketplaceService.getServiceRequestById(id));
    }

    @PatchMapping("/requests/{id}/status")
    public ResponseEntity<ServiceRequest> updateServiceRequestStatus(
            @PathVariable String id,
            HttpServletRequest httpRequest,
            @Valid @RequestBody UpdateServiceRequestStatusRequest request
    ) {
        Jwt jwt = identity.require(httpRequest);
        ServiceRequest serviceRequest = marketplaceService.getServiceRequestById(id);
        String role = jwt.getClaimAsString("role");
        if (!"ADMIN".equals(role) && !jwt.getClaimAsString("userId").equals(serviceRequest.getOrganizerId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return ResponseEntity.ok(marketplaceService.updateServiceRequestStatus(id, request.getStatus()));
    }

    @DeleteMapping("/requests/{id}")
    public ResponseEntity<Void> deleteServiceRequest(
            @PathVariable String id,
            HttpServletRequest httpRequest
    ) {
        Jwt jwt = identity.require(httpRequest);
        marketplaceService.deleteServiceRequest(id, jwt.getClaimAsString("userId"));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/requests/{requestId}/proposals")
    public ResponseEntity<ServiceProposal> submitProposal(
            @PathVariable String requestId,
            HttpServletRequest httpRequest,
            @Valid @RequestBody SubmitProposalRequest request
    ) {
        Jwt jwt = identity.require(httpRequest);
        if (!"VENDOR".equals(jwt.getClaimAsString("role"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        String vendorId = jwt.getClaimAsString("userId");
        String vendorName = jwt.getClaimAsString("fullName");
        if (vendorName == null || vendorName.isBlank()) vendorName = "Vendor";
        request.setRequestId(requestId);
        ServiceProposal proposal = marketplaceService.submitProposal(
                request, vendorId, vendorName, jwt.getSubject(), request.getVendorPhone(), request.getVendorAvatar()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(proposal);
    }

    @GetMapping("/requests/{requestId}/proposals")
    public ResponseEntity<List<ServiceProposal>> getRequestProposals(@PathVariable String requestId) {
        return ResponseEntity.ok(marketplaceService.getServiceProposals(requestId, null));
    }

    @GetMapping("/vendor/proposals")
    public ResponseEntity<List<ServiceProposal>> getVendorProposals(HttpServletRequest httpRequest) {
        Jwt jwt = identity.require(httpRequest);
        if (!"VENDOR".equals(jwt.getClaimAsString("role"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return ResponseEntity.ok(marketplaceService.getServiceProposals(null, jwt.getClaimAsString("userId")));
    }

    @PostMapping("/proposals/{proposalId}/accept")
    public ResponseEntity<ServiceProposal> acceptProposal(
            @PathVariable String proposalId,
            HttpServletRequest httpRequest
    ) {
        Jwt jwt = identity.require(httpRequest);
        String organizerId = jwt.getClaimAsString("userId");
        return ResponseEntity.ok(marketplaceService.acceptProposal(proposalId, organizerId));
    }

    @PostMapping("/proposals/{proposalId}/reject")
    public ResponseEntity<ServiceProposal> rejectProposal(
            @PathVariable String proposalId,
            HttpServletRequest httpRequest
    ) {
        Jwt jwt = identity.require(httpRequest);
        String organizerId = jwt.getClaimAsString("userId");
        return ResponseEntity.ok(marketplaceService.rejectProposal(proposalId, organizerId));
    }
}
