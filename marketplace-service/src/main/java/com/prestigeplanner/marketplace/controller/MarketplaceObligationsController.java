package com.prestigeplanner.marketplace.controller;

import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

@RestController
@RequestMapping("/api/v1/internal/marketplace")
public class MarketplaceObligationsController {
    private final ServiceBookingRepository bookings;
    private final String serviceToken;

    public MarketplaceObligationsController(ServiceBookingRepository bookings,
            @Value("${CHAT_MARKETPLACE_INTERNAL_TOKEN:}") String serviceToken) {
        this.bookings = bookings;
        this.serviceToken = serviceToken;
    }

    @GetMapping("/obligations")
    public Obligations obligations(@RequestHeader(value = "X-Service-Token", required = false) String token,
            @RequestParam String userId, @RequestParam String role) {
        checkToken(token);
        if (userId.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        long count = switch (role) {
            case "ORGANIZER" -> bookings.countOpenByOrganizerId(userId);
            case "VENDOR" -> bookings.countOpenByVendorId(userId);
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        };
        return new Obligations(count == 0, count == 0 ? List.of() : List.of(
                new Blocker("marketplace-service", "OPEN_BOOKINGS", "Có đặt dịch vụ chưa hoàn tất", count)));
    }

    private void checkToken(String token) {
        if (serviceToken.isBlank() || token == null || !MessageDigest.isEqual(
                serviceToken.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
    }

    @GetMapping("/bookings/{bookingId}/release-eligibility")
    public Eligibility eligibility(@PathVariable String bookingId, @RequestHeader(value = "X-Service-Token", required = false) String token) {
        checkToken(token);
        var b = bookings.findById(bookingId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        String outcome = "WAIT", reason = null;
        if ("WORK_ACCEPTED".equals(b.getStatus())) outcome = "SETTLE";
        else if ("REFUNDED".equals(b.getStatus())) { outcome = "REFUND"; reason = "Khiếu nại: hoàn tiền cho nhà tổ chức"; }
        else if ("CANCELLED".equals(b.getStatus()) && b.getDepositPaidAt() != null) {
            if (Boolean.TRUE.equals(b.getLateDeposit())) { outcome = "REFUND"; reason = "Thanh toán cọc sau khi đơn đã hủy"; }
            else if ("ORGANIZER".equals(b.getCancelledBy()) || "EVENT".equals(b.getCancelledBy())) outcome = "FORFEIT";
            else if ("VENDOR".equals(b.getCancelledBy())) { outcome = "REFUND"; reason = "Nhà cung cấp hủy đơn"; }
        }
        return new Eligibility(b.getId(), b.getStatus(), b.getEventId(), b.getOrganizerId(), b.getVendorId(), b.getQuotedPrice(), b.getDepositAmount(), b.getDepositPaymentId(), outcome, reason);
    }
    public record Eligibility(String bookingId, String status, String eventId, String organizerId, String vendorId, Long quotedPrice, Long depositAmount, String depositPaymentId, String outcome, String reason) { }

    public record Obligations(boolean clear, List<Blocker> blockers) { }
    public record Blocker(String source, String code, String message, long count) { }
}
