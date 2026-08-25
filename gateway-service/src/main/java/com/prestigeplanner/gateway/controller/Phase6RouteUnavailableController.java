package com.prestigeplanner.gateway.controller;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import com.prestigeplanner.gateway.filter.CorrelationIdFilter;
import com.prestigeplanner.gateway.security.JwtVerificationGlobalFilter;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public final class Phase6RouteUnavailableController {
    @GetMapping("/internal/phase6/unavailable")
    public ResponseEntity<Map<String, String>> unavailable(@RequestParam String phase6Route) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                "code", "PHASE6_ROUTE_UNAVAILABLE",
                "message", "Phase 6 read route is temporarily unavailable during rollback",
                "route", phase6Route));
    }
}
