package com.prestigeplanner.marketplace.controller;

import com.prestigeplanner.marketplace.entity.BookingContract;
import com.prestigeplanner.marketplace.entity.BookingSiteSurvey;
import com.prestigeplanner.marketplace.security.TrustedIdentity;
import com.prestigeplanner.marketplace.service.BookingComplianceService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/marketplace/bookings")
public class BookingComplianceController {

    private final BookingComplianceService compliance;
    private final TrustedIdentity identity;

    public BookingComplianceController(BookingComplianceService compliance, TrustedIdentity identity) {
        this.compliance = compliance;
        this.identity = identity;
    }

    @GetMapping("/{id}/survey")
    public ResponseEntity<BookingSiteSurvey> getSurvey(@PathVariable String id, HttpServletRequest request) {
        return ResponseEntity.ok(compliance.getSurvey(id, identity.require(request)));
    }

    @PutMapping("/{id}/survey")
    public ResponseEntity<BookingSiteSurvey> submitSurvey(
            @PathVariable String id,
            @RequestBody Map<String, Object> body,
            HttpServletRequest request
    ) {
        return ResponseEntity.ok(compliance.submitSurvey(id, body, identity.require(request)));
    }

    @PostMapping("/{id}/survey/review")
    public ResponseEntity<BookingSiteSurvey> reviewSurvey(
            @PathVariable String id,
            @RequestBody Map<String, Object> body,
            HttpServletRequest request
    ) {
        boolean approved = Boolean.TRUE.equals(body.get("approved"))
                || "true".equalsIgnoreCase(String.valueOf(body.get("approved")));
        String note = body.get("vendorNote") != null ? String.valueOf(body.get("vendorNote")) : null;
        return ResponseEntity.ok(compliance.reviewSurvey(id, approved, note, identity.require(request)));
    }

    @GetMapping("/{id}/contract")
    public ResponseEntity<BookingContract> getContract(@PathVariable String id, HttpServletRequest request) {
        return ResponseEntity.ok(compliance.getOrInitContract(id, identity.require(request)));
    }

    @PostMapping("/{id}/contract/sign")
    public ResponseEntity<BookingContract> signContract(
            @PathVariable String id,
            @RequestBody(required = false) Map<String, Object> body,
            HttpServletRequest request
    ) {
        String forwarded = request.getHeader("X-Forwarded-For");
        String ip = forwarded != null && !forwarded.isBlank()
                ? forwarded.split(",")[0].trim()
                : request.getRemoteAddr();
        return ResponseEntity.ok(compliance.signContract(id, body, ip, identity.require(request)));
    }

    @GetMapping("/{id}/contract/pdf")
    public ResponseEntity<byte[]> downloadContractPdf(@PathVariable String id, HttpServletRequest request) {
        byte[] pdf = compliance.renderContractPdf(id, identity.require(request));
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=hop-dong-" + id + ".pdf")
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .body(pdf);
    }
}
