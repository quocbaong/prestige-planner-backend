package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.dto.request.TemplateRequest;
import com.prestigeplanner.event.dto.response.TemplateResponse;
import com.prestigeplanner.event.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.util.*;

@Service
@RequiredArgsConstructor
public class TemplateServiceImpl implements TemplateService {
    private final EventApplicationService events;

    @Override
    public List<TemplateResponse> findAll(UUID owner) {
        return events.templates(owner);
    }

    @Override
    public TemplateResponse create(UUID owner, TemplateRequest r) {
        return events.createTemplate(owner, r);
    }
}
