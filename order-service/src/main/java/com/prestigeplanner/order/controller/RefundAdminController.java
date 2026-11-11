package com.prestigeplanner.order.controller;

import com.prestigeplanner.order.config.Identity;
import com.prestigeplanner.order.dto.request.ResolveRefundRequest;
import com.prestigeplanner.order.dto.response.RefundRequestResponse;
import com.prestigeplanner.order.service.RefundAdminService;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "prestigeplanner.order.persistence-enabled", havingValue = "true")
@RequiredArgsConstructor
public class RefundAdminController {
    private final RefundAdminService service;

    @GetMapping("/api/v1/admin/refunds")
    public List<RefundRequestResponse> queue(
            @RequestParam(defaultValue = "REQUIRED") String status) {
        return service.queue(status);
    }

    /**
     * Closes a refund work item. The capture already happened and the order is already cancelled;
     * resolving this row records that the money was returned and who closed it, not that a refund
     * was initiated here.
     */
    @PostMapping("/api/v1/admin/refunds/{id}/resolve")
    public RefundRequestResponse resolve(
            @PathVariable UUID id,
            @Valid @RequestBody(required = false) ResolveRefundRequest body,
            Authentication authentication) {
        return service.resolve(id, Identity.user(authentication), body == null ? null : body.getNote());
    }
}
