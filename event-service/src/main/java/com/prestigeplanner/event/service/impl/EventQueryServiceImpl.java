package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.dto.request.EventFilterRequest;
import com.prestigeplanner.event.dto.response.*;
import com.prestigeplanner.event.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.util.*;

@Service
@RequiredArgsConstructor
public class EventQueryServiceImpl implements EventQueryService {
    private final EventApplicationService events;

    @Override
    public EventPageResponse page(EventFilterRequest filter, int page, int size) {
        return events.publicPage(filter, page, size);
    }

    @Override
    public List<EventSummaryResponse> featured() {
        return events.featured();
    }

    @Override
    public List<EventSummaryResponse> upcoming() {
        return events.upcoming();
    }

    @Override
    public EventDetailResponse detail(String slug) {
        return events.publicDetail(slug);
    }

    @Override
    public List<ScheduleResponse> schedules(UUID id) {
        return events.schedules(id);
    }

    @Override
    public List<TimelineResponse> timelines(UUID id) {
        return events.timelines(id);
    }
}
