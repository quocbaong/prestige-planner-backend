package com.prestigeplanner.user.controller;
import com.prestigeplanner.user.dto.response.RoleRevocationResponse;
import com.prestigeplanner.user.service.RoleRevocationService;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
@RestController
@RequestMapping("/api/v1/users/me/role-revocation-requests")
public class RoleRevocationController {
    private final RoleRevocationService service;
    public RoleRevocationController(RoleRevocationService service) { this.service=service; }
    @PostMapping public ResponseEntity<RoleRevocationResponse> submit(@AuthenticationPrincipal Jwt jwt, @RequestBody(required=false) Request body) {
        UUID user=identity(jwt); return ResponseEntity.status(201).body(service.submit(user,jwt.getClaimAsString("role"),body == null ? null : body.reason()));
    }
    @GetMapping("/latest") public ResponseEntity<RoleRevocationResponse> latest(@AuthenticationPrincipal Jwt jwt) {
        return service.latest(identity(jwt)).map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }
    @PostMapping("/{id}/withdraw") public ResponseEntity<Void> withdraw(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        service.withdraw(identity(jwt),id); return ResponseEntity.noContent().build();
    }
    public record Request(String reason) {}
    static UUID identity(Jwt jwt) {
        if (jwt == null || !("ORGANIZER".equals(jwt.getClaimAsString("role")) || "VENDOR".equals(jwt.getClaimAsString("role")))) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Không có quyền");
        String id=jwt.getClaimAsString("userId"); if (id == null || id.isBlank()) id=jwt.getSubject();
        try { return UUID.fromString(id); } catch (RuntimeException ex) { throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Danh tính không hợp lệ"); }
    }
}
