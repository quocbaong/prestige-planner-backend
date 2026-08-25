package com.prestigeplanner.event.service;

import com.prestigeplanner.event.dto.request.TemplateRequest;
import com.prestigeplanner.event.dto.response.TemplateResponse;

import java.util.*;

public interface TemplateService {
    List<TemplateResponse> findAll(UUID owner);

    TemplateResponse create(UUID owner, TemplateRequest r);
}
