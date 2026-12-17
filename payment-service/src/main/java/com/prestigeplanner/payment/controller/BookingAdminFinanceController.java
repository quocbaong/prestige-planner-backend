package com.prestigeplanner.payment.controller;

import com.prestigeplanner.payment.config.PaymentIdentity;
import com.prestigeplanner.payment.service.BookingAdminFinanceService;
import com.prestigeplanner.payment.service.EscrowService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/finance")
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class BookingAdminFinanceController {
    private final BookingAdminFinanceService service;
    public BookingAdminFinanceController(BookingAdminFinanceService service) { this.service=service; }
    @GetMapping("/escrow/bookings")
    public EscrowService.PageResult<BookingAdminFinanceService.BookingEscrowRow> bookingEscrows(
            @RequestParam(defaultValue = "HELD") String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return service.bookingEscrows(status, page, size);
    }
    @GetMapping("/booking-refunds")
    public List<BookingAdminFinanceService.RefundRow> refunds(@RequestParam String status) { return service.refunds(status); }
    public record ConfirmRequest(String note) { }
    @PostMapping("/booking-refunds/{holdId}/confirm")
    public Map<String,String> confirm(@PathVariable UUID holdId, @RequestBody(required=false) ConfirmRequest body,
            Authentication auth, HttpServletRequest request) {
        return service.confirm(holdId, PaymentIdentity.user(auth, request), body == null ? null : body.note());
    }
    @GetMapping("/booking-shortfalls")
    public List<BookingAdminFinanceService.ShortfallRow> shortfalls(@RequestParam String status) { return service.shortfalls(status); }
}
