package com.prestigeplanner.gateway.controller;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public final class Phase9RouteUnavailableController {
    @RequestMapping("/internal/phase9/skeleton-unavailable")
    public ResponseEntity<Map<String, String>> unavailable(@RequestParam String skeletonRoute) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                "code", "SKELETON_ROUTE_DISABLED",
                "message", "The skeleton service has no public business contract",
                "route", skeletonRoute));
    }
}
