package com.prestigeplanner.payment.controller;

import com.prestigeplanner.payment.config.PaymentIdentity;
import com.prestigeplanner.payment.provider.PaymentContext;
import com.prestigeplanner.payment.dto.request.CreateWithdrawalRequest;
import com.prestigeplanner.payment.dto.request.PaymentAuthorizationRequest;
import com.prestigeplanner.payment.dto.request.ProcessWithdrawalRequest;
import com.prestigeplanner.payment.dto.response.FinanceOverviewResponse;
import com.prestigeplanner.payment.dto.response.PaymentAuthorizationResponse;
import com.prestigeplanner.payment.dto.response.PaymentCancellationResponse;
import com.prestigeplanner.payment.dto.response.TransactionResponse;
import com.prestigeplanner.payment.dto.response.WithdrawalResponse;
import com.prestigeplanner.payment.dto.response.EscrowHoldResponse;
import java.util.List;
import com.prestigeplanner.payment.service.PaymentFinanceService;
import com.prestigeplanner.payment.service.WithdrawalProofService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import com.prestigeplanner.payment.service.EscrowService;
import com.prestigeplanner.payment.service.BookingSettlementService;
import com.prestigeplanner.payment.service.PaymentReportService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class PaymentFinanceController {
    private final PaymentFinanceService service;
    private final PaymentReportService reports;
    private final EscrowService escrow;
    private final WithdrawalProofService proofs;
    private final BookingSettlementService bookingSettlement;
    public PaymentFinanceController(PaymentFinanceService service, PaymentReportService reports, EscrowService escrow, WithdrawalProofService proofs, BookingSettlementService bookingSettlement) {
        this.service = service;
        this.reports = reports;
        this.escrow = escrow;
        this.proofs = proofs;
        this.bookingSettlement = bookingSettlement;
    }

    @PostMapping("/internal/payments/authorize")
    public PaymentAuthorizationResponse authorize(@Valid @RequestBody PaymentAuthorizationRequest request) {
        if ("SERVICE_BOOKING".equals(request.getPurpose())) {
            return service.authorize(request.getRegistrationId(), request.getUserId(), request.getEventId(),
                    request.getOrganizerId(), request.getAmount(), request.getDescription(), request.getProvider(),
                    new PaymentContext(request.getPurpose(), request.getPayeeType(),
                            request.getVendorId(), request.getBookingId(), request.getPaymentKind()));
        }
        return service.authorize(request.getRegistrationId(), request.getUserId(), request.getEventId(), request.getOrganizerId(), request.getAmount(), request.getDescription(), request.getProvider());
    }

    /**
     * Closes the gateway link for a registration that order-service has cancelled or released. The
     * endpoint is idempotent because both the attendee and the cleanup job can reach it.
     */
    @PostMapping("/internal/payments/{registrationId}/cancel")
    public PaymentCancellationResponse cancel(@PathVariable UUID registrationId,
                                              @RequestBody(required = false) Map<String, String> body) {
        return service.cancel(registrationId, body == null ? null : body.get("reason"));
    }

    /** order-service recorded a refund work item: park the sale's escrow so no release pays it out. */
    @PostMapping("/internal/payments/{registrationId}/refund-hold")
    public Map<String, String> freezeForRefund(@PathVariable UUID registrationId,
                                               @RequestBody(required = false) Map<String, String> body) {
        return Map.of("status", escrow.freezeForRefund(registrationId, body == null ? null : body.get("reason")));
    }

    /** An admin resolved the refund in order-service: take the money out of escrow and the provider cash. */
    @PostMapping("/internal/payments/{registrationId}/refund")
    public Map<String, String> refund(@PathVariable UUID registrationId,
                                      @RequestBody(required = false) Map<String, String> body) {
        String actor = body == null ? null : body.get("actorId");
        return Map.of("status", escrow.refund(registrationId,
                actor == null || actor.isBlank() ? null : UUID.fromString(actor), body == null ? null : body.get("note")));
    }

    @GetMapping("/organizer/finance/overview")
    public FinanceOverviewResponse overview(Authentication auth, HttpServletRequest request) { return service.overview(PaymentIdentity.user(auth, request)); }
    @GetMapping("/organizer/finance/transactions")
    public List<TransactionResponse> transactions(Authentication auth, HttpServletRequest request) { return service.transactions(PaymentIdentity.user(auth, request)); }
    @PostMapping("/organizer/finance/withdrawals")
    public ResponseEntity<WithdrawalResponse> createWithdrawal(Authentication auth, HttpServletRequest request, @Valid @RequestBody CreateWithdrawalRequest body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.createWithdrawal(PaymentIdentity.user(auth, request), body));
    }
    @GetMapping("/organizer/finance/withdrawals")
    public List<WithdrawalResponse> withdrawals(Authentication auth, HttpServletRequest request) { return service.withdrawals(PaymentIdentity.user(auth, request)); }
    @GetMapping("/organizer/dashboard/finance")
    public Map<String, Object> dashboardFinance(Authentication auth, HttpServletRequest request) {
        UUID owner = PaymentIdentity.user(auth, request);
        return Map.of("overview", service.overview(owner), "metrics", service.metrics(owner, "month"));
    }
    @GetMapping("/organizer/dashboard/revenue")
    public List<Map<String, Object>> revenue(Authentication auth, HttpServletRequest request, @RequestParam(defaultValue = "month") String groupBy) {
        return service.revenueMetrics(PaymentIdentity.user(auth, request), groupBy);
    }
    @GetMapping("/organizer/reports/financial")
    public ResponseEntity<byte[]> financialReport(Authentication auth, HttpServletRequest request, @RequestParam(defaultValue = "excel") String format) {
        PaymentReportService.ReportArtifact report = reports.exportFinancialReport(PaymentIdentity.user(auth, request), format);
        return ResponseEntity.ok().contentType(report.mediaType())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + report.filename())
                .body(report.body());
    }

    @GetMapping("/admin/finance/overview")
    public Map<String, Object> adminOverview() { return service.adminOverview(); }
    @GetMapping("/admin/finance/transactions")
    public List<TransactionResponse> adminTransactions() { return service.allTransactions(); }
    @GetMapping("/admin/finance/withdrawals")
    public List<WithdrawalResponse> adminWithdrawals() { return service.allWithdrawals(); }
    @PostMapping("/admin/finance/withdrawals/{withdrawalId}/process")
    public WithdrawalResponse processWithdrawal(@PathVariable UUID withdrawalId, Authentication auth,
                                                HttpServletRequest request,
                                                @Valid @RequestBody ProcessWithdrawalRequest body) {
        return service.processWithdrawal(withdrawalId, PaymentIdentity.user(auth, request),
                body.getStatus(), body.getAdminNote(), body.getTransferReference());
    }

    @PostMapping(value = "/admin/finance/withdrawals/{withdrawalId}/proof", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Void> uploadWithdrawalProof(@PathVariable UUID withdrawalId, Authentication auth,
                                                       HttpServletRequest request, @RequestPart("file") MultipartFile file)
            throws IOException {
        proofs.upload(withdrawalId, PaymentIdentity.user(auth, request), file);
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }

    @PutMapping(value = "/admin/finance/withdrawals/{withdrawalId}/proof", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Void> replaceWithdrawalProof(@PathVariable UUID withdrawalId, Authentication auth,
            HttpServletRequest request, @RequestPart("file") MultipartFile file,
            @RequestParam("reason") String reason, @RequestParam("expectedVersion") int expectedVersion)
            throws IOException {
        proofs.replace(withdrawalId, PaymentIdentity.user(auth, request), file, reason, expectedVersion);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/admin/finance/withdrawals/{withdrawalId}/proof/versions")
    public List<WithdrawalProofService.ProofVersion> withdrawalProofHistory(@PathVariable UUID withdrawalId) {
        return proofs.history(withdrawalId);
    }

    @GetMapping("/admin/finance/withdrawals/{withdrawalId}/proof/versions/{version}")
    public ResponseEntity<byte[]> withdrawalProofVersion(@PathVariable UUID withdrawalId, @PathVariable int version) {
        return proofResponse(proofs.getVersion(withdrawalId, version));
    }

    @GetMapping("/admin/finance/withdrawals/{withdrawalId}/proof")
    public ResponseEntity<byte[]> adminWithdrawalProof(@PathVariable UUID withdrawalId) {
        return proofResponse(proofs.get(withdrawalId, null));
    }

    @GetMapping("/organizer/finance/withdrawals/{withdrawalId}/proof")
    public ResponseEntity<byte[]> organizerWithdrawalProof(@PathVariable UUID withdrawalId, Authentication auth,
                                                            HttpServletRequest request) {
        return proofResponse(proofs.get(withdrawalId, PaymentIdentity.user(auth, request)));
    }

    private ResponseEntity<byte[]> proofResponse(WithdrawalProofService.Proof proof) {
        String extension = switch (proof.contentType()) {
            case "image/png" -> ".png";
            case "image/jpeg" -> ".jpg";
            default -> ".pdf";
        };
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(proof.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=withdrawal-proof" + extension)
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header("X-Content-Type-Options", "nosniff").body(proof.content());
    }

    /**
     * The one action that turns escrowed money into a withdrawable balance. The reason is part of the
     * request because the transition is only explainable later if it was recorded now.
     */
    @PostMapping("/admin/finance/bookings/{bookingId}/settle")
    public BookingSettlementService.Result settleBooking(@PathVariable String bookingId) {
        BookingSettlementService.Result result = bookingSettlement.settle(bookingId);
        if (!"SETTLED".equals(result.outcome()) && !"FORFEITED".equals(result.outcome()))
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.CONFLICT,
                    result.reason() == null || result.reason().isBlank() ? "Đơn dịch vụ chưa thể quyết toán" : result.reason());
        return result;
    }

    @PostMapping("/admin/finance/escrow/{holdId}/release")
    public EscrowService.EscrowRelease releaseEscrow(@PathVariable UUID holdId, Authentication auth,
                                                     HttpServletRequest request,
                                                     @RequestBody(required = false) Map<String, String> body) {
        return escrow.release(holdId, PaymentIdentity.user(auth, request),
                body == null ? null : body.get("reason"));
    }

    @PostMapping("/admin/finance/escrow/events/{eventId}/release")
    public List<EscrowService.EscrowRelease> releaseEventEscrow(@PathVariable UUID eventId, Authentication auth,
                                                                 HttpServletRequest request,
                                                                 @RequestBody(required = false) Map<String, String> body) {
        return escrow.releaseEvent(eventId, PaymentIdentity.user(auth, request), body == null ? null : body.get("reason"));
    }

    @GetMapping("/admin/finance/escrow/holds")
    public List<EscrowHoldResponse> listEscrowHolds(
            @RequestParam(required = false, defaultValue = "HELD") String status) {
        return escrow.listHolds(status);
    }

    @GetMapping("/admin/finance/escrow/events")
    public EscrowService.PageResult<EscrowService.EventEscrowSummary> listEscrowEvents(
            @RequestParam(defaultValue = "HELD") String status, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return escrow.listEvents(status, page, size);
    }

    @GetMapping("/admin/finance/escrow/events/{eventId}/holds")
    public EscrowService.PageResult<EscrowHoldResponse> listEventEscrowHolds(
            @PathVariable String eventId, @RequestParam(defaultValue = "HELD") String status,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        UUID id;
        try { id = "unidentified".equals(eventId) ? null : UUID.fromString(eventId); }
        catch (IllegalArgumentException ex) { throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid event id"); }
        return escrow.listEventHolds(id, status, page, size);
    }
    @GetMapping("/admin/finance/export")
    public ResponseEntity<byte[]> adminFinanceExport() {
        PaymentReportService.ReportArtifact report = reports.exportAdminFinanceReport();
        return ResponseEntity.ok().contentType(report.mediaType())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + report.filename())
                .body(report.body());
    }
    @GetMapping("/admin/dashboard/finance")
    public Map<String, Object> adminDashboardFinance() { return service.adminOverview(); }
    @GetMapping("/admin/settings/payment")
    public Map<String, String> paymentSettings() { return service.paymentSettings(); }
    @PostMapping("/admin/settings/payment")
    public Map<String, String> updatePaymentSettings(@RequestBody Map<String, String> body) { return service.updatePaymentSettings(body); }
}
