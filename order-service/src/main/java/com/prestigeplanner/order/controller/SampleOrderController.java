package com.prestigeplanner.order.controller;

import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;
import com.prestigeplanner.order.service.SampleOrderService;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/internal/phase2/sample-orders")
@ConditionalOnProperty(name = "prestigeplanner.sample-flow.enabled", havingValue = "true")
@RequiredArgsConstructor
public class SampleOrderController {
    private final SampleOrderService service;

    @PostMapping
    public ResponseEntity<SampleOrderCreatedResponse> create(
            @RequestBody Map<String, String> body) {
        return ResponseEntity.accepted()
                .body(service.create(body.getOrDefault("description", "phase2-sample")));
    }
}
