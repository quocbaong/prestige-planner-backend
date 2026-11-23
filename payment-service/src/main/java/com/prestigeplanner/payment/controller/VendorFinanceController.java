package com.prestigeplanner.payment.controller;

import com.prestigeplanner.payment.config.PaymentIdentity;
import com.prestigeplanner.payment.dto.request.CreateWithdrawalRequest;
import com.prestigeplanner.payment.dto.response.*;
import com.prestigeplanner.payment.service.VendorFinanceService;
import com.prestigeplanner.payment.service.WithdrawalProofService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/vendor/finance")
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class VendorFinanceController {
    private final VendorFinanceService service;
    private final WithdrawalProofService proofs;
    public VendorFinanceController(VendorFinanceService service, WithdrawalProofService proofs) {
        this.service = service;
        this.proofs = proofs;
    }
    @GetMapping("/overview")
    public FinanceOverviewResponse overview(Authentication auth, HttpServletRequest request) {
        return service.overview(PaymentIdentity.user(auth, request));
    }
    @GetMapping("/transactions")
    public List<TransactionResponse> transactions(Authentication auth, HttpServletRequest request) {
        return service.transactions(PaymentIdentity.user(auth, request));
    }
    @GetMapping("/withdrawals")
    public List<WithdrawalResponse> withdrawals(Authentication auth, HttpServletRequest request) {
        return service.withdrawals(PaymentIdentity.user(auth, request));
    }
    @PostMapping("/withdrawals")
    public ResponseEntity<WithdrawalResponse> createWithdrawal(Authentication auth, HttpServletRequest request,
                                                               @Valid @RequestBody CreateWithdrawalRequest body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(
                service.createWithdrawal(PaymentIdentity.user(auth, request), body));
    }
    @GetMapping("/withdrawals/{id}/proof")
    public ResponseEntity<byte[]> proof(@PathVariable UUID id, Authentication auth, HttpServletRequest request) {
        var proof = proofs.get(id, PaymentIdentity.user(auth, request), "VENDOR");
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
}
