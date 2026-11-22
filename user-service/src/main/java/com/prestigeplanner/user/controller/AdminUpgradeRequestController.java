package com.prestigeplanner.user.controller;

import com.prestigeplanner.user.dto.response.AdminUpgradeRequestResponse;
import com.prestigeplanner.user.service.AdminUpgradeRequestService;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin/upgrade-requests")
public class AdminUpgradeRequestController {
    private final AdminUpgradeRequestService service;
    public AdminUpgradeRequestController(AdminUpgradeRequestService service) { this.service = service; }
    @GetMapping
    public AdminUpgradeRequestService.PageResult list(@RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return service.list(status, page, size);
    }
    @GetMapping("/{id}")
    public AdminUpgradeRequestResponse detail(@PathVariable UUID id) { return service.detail(id); }
    @GetMapping("/{id}/document")
    public ResponseEntity<InputStreamResource> document(@PathVariable UUID id) {
        var document = service.document(id);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(document.stored().contentType()))
                .contentLength(document.stored().length())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().filename(document.name(), StandardCharsets.UTF_8).build().toString())
                .body(new InputStreamResource(document.stored().stream()));
    }
    @PostMapping("/{id}/approve")
    public AdminUpgradeRequestResponse approve(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt,
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization) { return service.approve(id, identity(jwt), authorization); }
    @PostMapping("/{id}/reject")
    public AdminUpgradeRequestResponse reject(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt, @RequestBody(required = false) RejectRequest body) {
        return service.reject(id, identity(jwt), body == null ? null : body.note());
    }
    public record RejectRequest(String note) {}
    private static UUID identity(Jwt jwt) {
        String id = jwt.getClaimAsString("userId");
        if (id == null || id.isBlank()) id = jwt.getSubject();
        try { return UUID.fromString(id); } catch (RuntimeException ex) { throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Danh tính không hợp lệ"); }
    }
}
