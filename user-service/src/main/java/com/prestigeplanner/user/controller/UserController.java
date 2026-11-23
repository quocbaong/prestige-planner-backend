package com.prestigeplanner.user.controller;

import com.prestigeplanner.user.dto.request.UpdateProfileRequest;
import com.prestigeplanner.user.dto.response.UserResponse;
import com.prestigeplanner.user.service.UserService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;
import java.util.List;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import com.prestigeplanner.user.dto.response.NotificationRecipientResponse;

@RestController
@RequiredArgsConstructor
public class UserController {
    private final UserService users;
    @Value("${prestigeplanner.user.obligations.payment-token}")
    private String paymentToken;

    record InternalBankAccount(String bankName, String accountNumber, String accountOwner) { }

    @GetMapping("/internal/users/{id}/bank-account")
    InternalBankAccount internalBankAccount(@PathVariable UUID id,
            @RequestHeader(value = "X-Service-Token", required = false) String token) {
        if (token == null || paymentToken == null || paymentToken.isBlank()
                || !MessageDigest.isEqual(paymentToken.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Token dịch vụ không hợp lệ");
        }
        var account = users.findBankAccount(id, "ORGANIZER");
        return new InternalBankAccount(account.bankName(), account.bankAccount(), account.bankOwner());
    }

    @GetMapping("/internal/users/{id}")
    UserResponse internal(@PathVariable UUID id) {
        return users.find(id);
    }

    @GetMapping("/internal/notification-recipients")
    List<NotificationRecipientResponse> notificationRecipients(@RequestParam(defaultValue = "all") String target) {
        return users.notificationRecipients(target);
    }

    @GetMapping("/api/v1/users")
    List<UserResponse> findAll() {
        return users.findAll();
    }

    @PatchMapping("/api/v1/users/{id}/verification")
    UserResponse toggleVerification(
            @PathVariable UUID id,
            @RequestParam boolean verified) {
        return users.updateVerification(id, verified);
    }

    @GetMapping("/api/v1/users/me/bank-account")
    UserService.BankAccount bankAccount(@org.springframework.security.core.annotation.AuthenticationPrincipal Jwt jwt) {
        return users.findBankAccount(bankAccountUserId(jwt), jwt.getClaimAsString("role"));
    }

    @PutMapping("/api/v1/users/me/bank-account")
    UserService.BankAccount updateBankAccount(
            @org.springframework.security.core.annotation.AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody UserService.BankAccount account) {
        return users.updateBankAccount(bankAccountUserId(jwt), jwt.getClaimAsString("role"), account);
    }

    private static UUID bankAccountUserId(Jwt jwt) {
        if (jwt == null || !("ORGANIZER".equals(jwt.getClaimAsString("role")) || "VENDOR".equals(jwt.getClaimAsString("role"))))
            throw new AccessDeniedException("Organizer or vendor authentication required");
        String id = jwt.getClaimAsString("userId");
        if (id == null || id.isBlank()) id = jwt.getSubject();
        try { return UUID.fromString(id); }
        catch (IllegalArgumentException | NullPointerException ex) { throw new AccessDeniedException("Invalid user identity"); }
    }

    @PutMapping("/api/v1/users/profile")
    UserResponse update(
            @org.springframework.security.core.annotation.AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody UpdateProfileRequest request) {
        UUID id = UUID.fromString(jwt.getClaimAsString("userId"));
        return users.update(id, request);
    }
}
