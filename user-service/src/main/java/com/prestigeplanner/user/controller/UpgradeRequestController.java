package com.prestigeplanner.user.controller;

import com.prestigeplanner.user.dto.request.UpgradeRequestData;
import com.prestigeplanner.user.dto.response.UpgradeRequestResponse;
import com.prestigeplanner.user.service.UpgradeRequestService;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import java.util.UUID;
import java.util.List;

@RestController
@RequestMapping("/api/v1/users/me/upgrade-requests")
public class UpgradeRequestController {
    private final UpgradeRequestService service;
    public UpgradeRequestController(UpgradeRequestService service) { this.service = service; }
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<UpgradeRequestResponse> submit(@AuthenticationPrincipal Jwt jwt, @RequestPart("data") UpgradeRequestData data,
            @RequestPart("document") List<MultipartFile> documents) {
        return ResponseEntity.status(201).body(service.submit(identity(jwt), data, oneDocument(documents, true)));
    }
    @GetMapping("/latest")
    public ResponseEntity<UpgradeRequestResponse> latest(@AuthenticationPrincipal Jwt jwt) {
        return service.latest(identity(jwt)).map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }
    @PutMapping(value = "/{id}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public UpgradeRequestResponse edit(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestPart("data") UpgradeRequestData data,
            @RequestPart(value = "document", required = false) List<MultipartFile> documents) {
        return service.edit(identity(jwt), id, data, oneDocument(documents, false));
    }
    @PostMapping("/{id}/withdraw")
    public ResponseEntity<Void> withdraw(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        service.withdraw(identity(jwt), id); return ResponseEntity.noContent().build();
    }
    private static MultipartFile oneDocument(List<MultipartFile> documents, boolean required) {
        if (documents == null && !required) return null;
        if (documents == null || documents.size() != 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Vui lòng cung cấp đúng một tài liệu xác minh");
        return documents.get(0);
    }
    private static UUID identity(Jwt jwt) {
        if (jwt == null || !"ATTENDEE".equals(jwt.getClaimAsString("role")))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Chỉ tài khoản người tham dự mới được nộp hồ sơ nâng cấp");
        String id = jwt.getClaimAsString("userId");
        if (id == null || id.isBlank()) id = jwt.getSubject();
        try { return UUID.fromString(id); } catch (RuntimeException e) { throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Danh tính không hợp lệ"); }
    }
}
