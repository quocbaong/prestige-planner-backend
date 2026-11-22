package com.prestigeplanner.marketplace.controller;

import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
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
        if (serviceToken.isBlank() || token == null || !MessageDigest.isEqual(
                serviceToken.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        if (userId.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        long count = switch (role) {
            case "ORGANIZER" -> bookings.countOpenByOrganizerId(userId);
            case "VENDOR" -> bookings.countOpenByVendorId(userId);
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        };
        return new Obligations(count == 0, count == 0 ? List.of() : List.of(
                new Blocker("marketplace-service", "OPEN_BOOKINGS", "Có đặt dịch vụ chưa hoàn tất", count)));
    }

    public record Obligations(boolean clear, List<Blocker> blockers) { }
    public record Blocker(String source, String code, String message, long count) { }
}
