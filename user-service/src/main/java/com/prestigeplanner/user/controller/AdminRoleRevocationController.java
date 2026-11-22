package com.prestigeplanner.user.controller;
import com.prestigeplanner.user.client.ObligationsClient;
import com.prestigeplanner.user.dto.response.RoleRevocationResponse;
import com.prestigeplanner.user.service.RoleRevocationService;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
@RestController
@RequestMapping("/api/v1/admin/role-revocation-requests")
public class AdminRoleRevocationController {
    private final RoleRevocationService service;
    public AdminRoleRevocationController(RoleRevocationService service) { this.service=service; }
    @GetMapping public RoleRevocationService.PageResult list(@RequestParam(required=false) String status, @RequestParam(defaultValue="0") int page, @RequestParam(defaultValue="20") int size) { return service.list(status,page,size); }
    @GetMapping("/{id}") public RoleRevocationResponse detail(@PathVariable UUID id) { return service.detail(id); }
    @GetMapping("/{id}/obligations") public ObligationsClient.Result obligations(@PathVariable UUID id) { return service.obligations(id); }
    @PostMapping("/{id}/approve") public RoleRevocationResponse approve(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt, @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization) { return service.approve(id,identity(jwt),authorization); }
    @PostMapping("/{id}/reject") public RoleRevocationResponse reject(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt, @RequestBody(required=false) Request body) { return service.reject(id,identity(jwt),body == null ? null : body.note()); }
    public record Request(String note) {}
    private static UUID identity(Jwt jwt) {
        String id=jwt.getClaimAsString("userId"); if (id == null || id.isBlank()) id=jwt.getSubject();
        try { return UUID.fromString(id); } catch (RuntimeException ex) { throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Danh tính không hợp lệ"); }
    }
}
