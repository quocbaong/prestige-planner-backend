package com.prestigeplanner.order.phase2;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/internal/phase2/sample-orders")
@ConditionalOnProperty(name = "prestigeplanner.sample-flow.enabled", havingValue = "true")
public class SampleOrderController {
    private final SampleOrderService service;

    public SampleOrderController(SampleOrderService service) { this.service = service; }

    @PostMapping
    public ResponseEntity<SampleOrderService.SampleOrderCreated> create(@RequestBody Map<String, String> body) {
        return ResponseEntity.accepted().body(service.create(body.getOrDefault("description", "phase2-sample")));
    }

}
