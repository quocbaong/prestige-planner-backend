package com.prestigeplanner.gateway.controller;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public final class Phase10RouteUnavailableController {
    @RequestMapping("/internal/phase10/ai-unavailable")
    public ResponseEntity<Map<String, String>> unavailable(@RequestParam String aiRoute) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                "code", "AI_ROUTE_DISABLED",
                "message", "AI Service is not public in the Phase 10 skeleton",
                "route", aiRoute));
    }
}
