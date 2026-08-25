package com.prestigeplanner.event.controller;

import com.prestigeplanner.event.config.Identity;
import com.prestigeplanner.event.dto.request.TemplateRequest;
import com.prestigeplanner.event.dto.response.TemplateResponse;
import com.prestigeplanner.event.service.TemplateService;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequiredArgsConstructor
public class TemplateController {
    private final TemplateService templates;

    @GetMapping("/api/v1/organizer/templates")
    List<TemplateResponse> list(Authentication a) {
        return templates.findAll(Identity.user(a));
    }

    @PostMapping("/api/v1/organizer/templates")
    ResponseEntity<TemplateResponse> create(
            Authentication a, @Valid @RequestBody TemplateRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(templates.create(Identity.user(a), r));
    }
}
