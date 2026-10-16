package com.prestigeplanner.marketplace.controller;

import com.prestigeplanner.marketplace.dto.request.*;
import com.prestigeplanner.marketplace.dto.response.MarketplaceStatsResponse;
import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.entity.ServicePackage;
import com.prestigeplanner.marketplace.service.MarketplaceService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.List;

@Slf4j
@RestController
@RequestMapping("/api/v1/marketplace")
@RequiredArgsConstructor
public class MarketplaceController {

    private final MarketplaceService marketplaceService;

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
        List<ServicePackage> result = marketplaceService.getServices(status, categoryId, search, vendorId, minPrice, maxPrice);
        return ResponseEntity.ok(result);
    }

    @GetMapping("/services/{id}")
    public ResponseEntity<ServicePackage> getServiceById(@PathVariable String id) {
        return ResponseEntity.ok(marketplaceService.getServiceById(id));
    }

    // ==========================================
    // ADMIN ENDPOINTS (APPROVAL / REVIEWS / STATS)
    // ==========================================

    @GetMapping("/admin/services")
    public ResponseEntity<List<ServicePackage>> getAdminServices(
            @RequestParam(required = false, defaultValue = "ALL") String status,
            @RequestParam(required = false) String categoryId,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String vendorId
    ) {
        List<ServicePackage> result = marketplaceService.getServices(status, categoryId, search, vendorId, null, null);
        return ResponseEntity.ok(result);
    }

    @GetMapping("/admin/stats")
    public ResponseEntity<MarketplaceStatsResponse> getAdminStats() {
        return ResponseEntity.ok(marketplaceService.getStats());
    }

    @PostMapping("/admin/services/{id}/approve")
    public ResponseEntity<ServicePackage> approveService(
            @PathVariable String id,
            @RequestBody(required = false) AdminReviewRequest request
    ) {
        String note = request != null ? request.getAdminNote() : null;
        return ResponseEntity.ok(marketplaceService.approveService(id, note));
    }

    @PostMapping("/admin/services/{id}/reject")
    public ResponseEntity<ServicePackage> rejectService(
            @PathVariable String id,
            @RequestBody(required = false) AdminReviewRequest request
    ) {
        String reason = request != null ? request.getReason() : null;
        return ResponseEntity.ok(marketplaceService.rejectService(id, reason));
    }

    @PostMapping("/admin/services/{id}/revision")
    public ResponseEntity<ServicePackage> requestRevision(
            @PathVariable String id,
            @RequestBody(required = false) AdminReviewRequest request
    ) {
        String reason = request != null ? request.getReason() : null;
        return ResponseEntity.ok(marketplaceService.requestRevision(id, reason));
    }

    @PostMapping("/admin/services/bulk-approve")
    public ResponseEntity<List<ServicePackage>> bulkApprove(
            @Valid @RequestBody BulkApproveRequest request
    ) {
        return ResponseEntity.ok(marketplaceService.bulkApprove(request.getIds(), request.getAdminNote()));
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
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestParam(required = false) String vendorId,
            @RequestParam(required = false) String status
    ) {
        String effectiveVendorId = (vendorId != null && !vendorId.trim().isEmpty()) ? vendorId : userId;
        return ResponseEntity.ok(marketplaceService.getServices(status, null, null, effectiveVendorId, null, null));
    }

    @PostMapping("/vendor/services")
    public ResponseEntity<ServicePackage> createService(
            @RequestHeader(value = "X-User-Id", required = false, defaultValue = "VND-001") String userId,
            @RequestHeader(value = "X-User-Name", required = false, defaultValue = "Đối tác Vendor") String userName,
            @RequestHeader(value = "X-User-Email", required = false, defaultValue = "vendor@prestigeplanner.com") String userEmail,
            @Valid @RequestBody CreateServiceRequest request
    ) {
        String decodedUserName = decodeHeader(userName);
        ServicePackage created = marketplaceService.createService(request, userId, decodedUserName, userEmail, request.getVendorPhone());
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PutMapping("/vendor/services/{id}")
    public ResponseEntity<ServicePackage> updateService(
            @PathVariable String id,
            @RequestBody UpdateServiceRequest request
    ) {
        return ResponseEntity.ok(marketplaceService.updateService(id, request));
    }

    @PatchMapping("/vendor/services/{id}/toggle-status")
    public ResponseEntity<ServicePackage> toggleStatus(@PathVariable String id) {
        return ResponseEntity.ok(marketplaceService.toggleStatus(id));
    }

    @DeleteMapping("/vendor/services/{id}")
    public ResponseEntity<Void> deleteService(@PathVariable String id) {
        marketplaceService.deleteService(id);
        return ResponseEntity.noContent().build();
    }

    // ==========================================
    // BOOKINGS / INQUIRIES (ORGANIZER & VENDOR)
    // ==========================================

    @PostMapping("/bookings")
    public ResponseEntity<ServiceBooking> createBooking(
            @RequestHeader(value = "X-User-Id", required = false, defaultValue = "ORG-001") String userId,
            @RequestHeader(value = "X-User-Name", required = false, defaultValue = "Nhà tổ chức sự kiện") String userName,
            @RequestHeader(value = "X-User-Email", required = false, defaultValue = "organizer@prestigeplanner.com") String userEmail,
            @Valid @RequestBody CreateBookingRequest request
    ) {
        String decodedUserName = decodeHeader(userName);
        ServiceBooking booking = marketplaceService.createBooking(request, userId, decodedUserName, userEmail, request.getOrganizerPhone());
        return ResponseEntity.status(HttpStatus.CREATED).body(booking);
    }

    @GetMapping("/bookings")
    public ResponseEntity<List<ServiceBooking>> getBookings(
            @RequestParam(required = false) String organizerId,
            @RequestParam(required = false) String vendorId,
            @RequestParam(required = false) String eventId,
            @RequestParam(required = false) String status
    ) {
        return ResponseEntity.ok(marketplaceService.getBookings(organizerId, vendorId, eventId, status));
    }

    @PatchMapping("/bookings/{id}/status")
    public ResponseEntity<ServiceBooking> updateBookingStatus(
            @PathVariable String id,
            @Valid @RequestBody UpdateBookingStatusRequest request
    ) {
        return ResponseEntity.ok(marketplaceService.updateBookingStatus(id, request.getStatus()));
    }
}
